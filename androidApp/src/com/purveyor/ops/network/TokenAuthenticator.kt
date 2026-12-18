package com.purveyor.ops.network

import android.content.Context
import com.purveyor.ops.security.AuthEventBus
import com.purveyor.ops.security.AuthSessionEvent
import com.purveyor.ops.security.DeviceIdentityProvider
import com.purveyor.ops.security.EncryptedTokenStore
import com.purveyor.ops.security.GeoFix
import com.purveyor.ops.security.LocationProvider
import com.purveyor.ops.security.LocationResult
import com.purveyor.ops.security.LocationTracker
import com.purveyor.ops.security.StoredAuthSession
import com.purveyor.ops.security.SubjectRole
import com.purveyor.ops.security.TokenStore
import com.purveyor.ops.time.TimeAuthorityClock
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Authenticator
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.Route
import org.json.JSONObject
import java.io.IOException

class AssetScopeViolationException(message: String) : IOException(message)

/**
 * Attaches `Authorization: Bearer ...` and `X-Device-Id` (for Technician sessions),
 * enforces client-side asset-scope / internal-ERP protection for QR-scoped Operator/Client tokens,
 * and checks for `403 DEVICE_REVOKED` / `403 OUTSIDE_GEOFENCE` responses to route the UI immediately.
 */
class PurveyorAuthInterceptor(
    private val tokenStore: TokenStore,
    private val deviceIdentityProvider: DeviceIdentityProvider,
    private val eventBus: AuthEventBus,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val session = tokenStore.getSession()

        // Client-side defense-in-depth: block cross-asset or ERP calls for machine-scoped sessions
        if (session != null && session.isMachineScoped) {
            enforceClientSideAssetScope(original, session)
        }

        val builder = original.newBuilder()
        val isAuthRoute = original.url.encodedPath.startsWith("/auth/")
        val hasAdminKey = original.header("X-Admin-Key") != null ||
            original.header("X-Inventory-Manager-Key") != null
        if (session != null && !isAuthRoute && !hasAdminKey) {
            // Always prefer the latest rotated token from EncryptedTokenStore so callers
            // holding stale Compose state tokens immediately use refreshed credentials.
            builder.header("Authorization", "Bearer ${session.accessToken}")
        }
        if (session == null || session.role == SubjectRole.TECHNICIAN) {
            if (original.header(DeviceIdentityProvider.HEADER_DEVICE_ID) == null) {
                builder.header(
                    DeviceIdentityProvider.HEADER_DEVICE_ID,
                    session?.deviceId ?: deviceIdentityProvider.getOrCreateDeviceId(),
                )
            }
        }

        val response = chain.proceed(builder.build())

        if (response.code == 403) {
            val bodyPeek = response.peekBody(4096).string()
            val errorCode = extractErrorCode(bodyPeek)
            val message = extractErrorMessage(bodyPeek)
            when (errorCode) {
                "DEVICE_REVOKED" -> {
                    tokenStore.clearSession()
                    eventBus.emit(AuthSessionEvent.DeviceRevoked(message))
                }
                "OUTSIDE_GEOFENCE", "MOCK_LOCATION_DETECTED", "LOCATION_ACCURACY_TOO_LOW" -> {
                    eventBus.emit(AuthSessionEvent.OutsideGeofence(session?.scopedAssetId, message))
                }
            }
        }
        return response
    }

    private fun enforceClientSideAssetScope(request: Request, session: StoredAuthSession) {
        val path = request.url.encodedPath
        val blockedPrefixes = listOf(
            "/erp/",
            "/technician/",
            "/admin/",
            "/api/ops/inventory-requests",
            "/api/ops/inventory-manager",
            "/api/ops/inventory-catalog",
            "/api/ops/admin/",
        )
        if (blockedPrefixes.any { path.startsWith(it) } || path.endsWith("/approved-parts")) {
            throw AssetScopeViolationException(
                "Scoped ${session.role.wireName} session cannot access internal route $path",
            )
        }
        val segments = request.url.pathSegments
        if (segments.size >= 2 && segments[0] == "assets") {
            val targetAssetId = segments[1]
            if (targetAssetId != session.scopedAssetId) {
                throw AssetScopeViolationException(
                    "Scoped session for ${session.scopedAssetId} cannot access asset $targetAssetId",
                )
            }
        }
        val assetsIndex = segments.indexOf("assets")
        if (assetsIndex >= 0 && assetsIndex + 1 < segments.size) {
            val targetAssetId = segments[assetsIndex + 1]
            if (targetAssetId != session.scopedAssetId) {
                throw AssetScopeViolationException(
                    "Scoped session for ${session.scopedAssetId} cannot access asset $targetAssetId",
                )
            }
        }
        val channelsIndex = segments.indexOf("channels")
        if (channelsIndex >= 0 && channelsIndex + 1 < segments.size) {
            val channelId = segments[channelsIndex + 1]
            val expectedChannelId = session.scopedAssetId?.let { "asset-$it" }
            if (expectedChannelId != null && !channelId.equals(expectedChannelId, ignoreCase = true)) {
                throw AssetScopeViolationException(
                    "Scoped session for ${session.scopedAssetId} cannot access channel $channelId",
                )
            }
        }
    }
}

/**
 * OkHttp [Authenticator] that intercepts `401` responses, calls `POST /auth/refresh` with the
 * device's current GPS fix, device/asset context, and monotonic timestamp envelope, persists
 * rotated tokens, and retries the failed request once.
 *
 * Routes to re-auth or locked sign-off via [AuthEventBus] on `403 DEVICE_REVOKED`,
 * `403 OUTSIDE_GEOFENCE`, or `401 REFRESH_TOKEN_REUSE_DETECTED`.
 */
class TokenAuthenticator(
    private val baseUrl: String,
    private val tokenStore: TokenStore,
    private val deviceIdentityProvider: DeviceIdentityProvider,
    private val locationProvider: LocationProvider,
    private val timeClock: TimeAuthorityClock,
    private val eventBus: AuthEventBus,
    private val refreshHttpClient: OkHttpClient = PurveyorApiConfig.createHttpClient(),
) : Authenticator {

    companion object {
        private const val HEADER_RETRY_COUNT = "X-Purveyor-Auth-Retry"
        private const val GPS_FIX_TIMEOUT_MS = 10_000L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }

    private val lock = Any()

    override fun authenticate(route: Route?, response: Response): Request? {
        // Avoid infinite retry loops: retry a failed request at most once after refresh
        val retryCount = response.request.header(HEADER_RETRY_COUNT)?.toIntOrNull() ?: 0
        if (retryCount >= 1) {
            return null
        }

        // Never attempt to refresh a failing /auth/refresh or /auth/technician/login call
        val reqPath = response.request.url.encodedPath
        if (reqPath.startsWith("/auth/")) {
            return null
        }

        synchronized(lock) {
            val currentSession = tokenStore.getSession() ?: return null

            // Check if another thread already refreshed the access token while we waited for the lock
            val attemptedAuth = response.request.header("Authorization")
            if (attemptedAuth != null && attemptedAuth != "Bearer ${currentSession.accessToken}") {
                return response.request.newBuilder()
                    .header("Authorization", "Bearer ${currentSession.accessToken}")
                    .header(HEADER_RETRY_COUNT, (retryCount + 1).toString())
                    .build()
            }

            val gpsTimeoutMs = if (currentSession.isMachineScoped) GPS_FIX_TIMEOUT_MS else 4_000L
            val locationResult = runBlocking {
                withTimeoutOrNull(gpsTimeoutMs) {
                    locationProvider.getCurrentFix()
                } ?: LocationResult.Unavailable("Timed out waiting for GPS fix after ${gpsTimeoutMs}ms")
            }
            val fix = when (locationResult) {
                is LocationResult.Success -> locationResult.fix
                is LocationResult.PermissionDenied -> {
                    if (currentSession.isMachineScoped) {
                        eventBus.emit(
                            AuthSessionEvent.OutsideGeofence(
                                currentSession.scopedAssetId,
                                "Location permission required to refresh geo-bound session",
                            ),
                        )
                        return null
                    }
                    // Technicians travel and also sync via background WorkManager where background
                    // location permission may be restricted; backend never bricks technician refresh.
                    GeoFix(
                        lat = currentSession.boundSiteLat ?: 0.0,
                        lng = currentSession.boundSiteLng ?: 0.0,
                        accuracyMeters = 500f,
                        isFromMockProvider = false,
                    )
                }
                is LocationResult.Unavailable -> {
                    if (currentSession.isMachineScoped) {
                        eventBus.emit(
                            AuthSessionEvent.OutsideGeofence(
                                currentSession.scopedAssetId,
                                "Unable to acquire GPS fix for geo-bound refresh: ${locationResult.reason}",
                            ),
                        )
                        return null
                    }
                    GeoFix(
                        lat = currentSession.boundSiteLat ?: 0.0,
                        lng = currentSession.boundSiteLng ?: 0.0,
                        accuracyMeters = 500f,
                        isFromMockProvider = false,
                    )
                }
            }

            val envelope = timeClock.captureEnvelope()
            val payload = JSONObject().apply {
                put("refresh_token", currentSession.refreshToken)
                put(
                    "location",
                    JSONObject().apply {
                        put("lat", fix.lat)
                        put("lng", fix.lng)
                        put("accuracy_m", fix.accuracyMeters.toDouble())
                        put("is_mock_location", fix.isFromMockProvider)
                    },
                )
                if (currentSession.role == SubjectRole.TECHNICIAN) {
                    put("device_id", currentSession.deviceId ?: deviceIdentityProvider.getOrCreateDeviceId())
                }
                put("device_timestamp", envelope.deviceTimestampIsoUtc)
                put("monotonic_elapsed_ms", envelope.monotonicElapsedMs)
            }

            val refreshReqBuilder = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/auth/refresh")
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))

            if (currentSession.role == SubjectRole.TECHNICIAN) {
                refreshReqBuilder.header(
                    DeviceIdentityProvider.HEADER_DEVICE_ID,
                    currentSession.deviceId ?: deviceIdentityProvider.getOrCreateDeviceId(),
                )
            }

            val refreshResponse = try {
                refreshHttpClient.newCall(refreshReqBuilder.build()).execute()
            } catch (_: IOException) {
                return null
            }

            refreshResponse.use { resp ->
                val rawBody = resp.body?.string().orEmpty()
                if (resp.isSuccessful) {
                    val json = JSONObject(rawBody)
                    val newAccess = json.getString("access_token")
                    val newRefresh = json.getString("refresh_token")
                    val serverIssuedAt = json.optString("server_issued_at", "")
                    if (serverIssuedAt.isNotBlank()) {
                        timeClock.syncFromServerIsoUtc(serverIssuedAt)
                    }

                    val updated = currentSession.copy(
                        accessToken = newAccess,
                        refreshToken = newRefresh,
                        serverIssuedAtIso = serverIssuedAt.ifBlank { currentSession.serverIssuedAtIso },
                    )
                    tokenStore.saveSession(updated)

                    return response.request.newBuilder()
                        .header("Authorization", "Bearer $newAccess")
                        .header(HEADER_RETRY_COUNT, (retryCount + 1).toString())
                        .build()
                }

                val errorCode = extractErrorCode(rawBody)
                val message = extractErrorMessage(rawBody)
                when {
                    resp.code == 403 && errorCode == "DEVICE_REVOKED" -> {
                        tokenStore.clearSession()
                        eventBus.emit(AuthSessionEvent.DeviceRevoked(message))
                    }
                    resp.code == 403 && (
                        errorCode == "OUTSIDE_GEOFENCE" ||
                            errorCode == "MOCK_LOCATION_DETECTED" ||
                            errorCode == "LOCATION_ACCURACY_TOO_LOW"
                        ) -> {
                        eventBus.emit(AuthSessionEvent.OutsideGeofence(currentSession.scopedAssetId, message))
                    }
                    errorCode == "REFRESH_TOKEN_REUSE_DETECTED" -> {
                        tokenStore.clearSession()
                        eventBus.emit(AuthSessionEvent.RefreshReuseDetected(message))
                    }
                    else -> {
                        tokenStore.clearSession()
                        eventBus.emit(AuthSessionEvent.SessionExpired(message))
                    }
                }
                return null
            }
        }
    }
}

internal fun extractErrorCode(body: String): String? = try {
    JSONObject(body).optString("error_code", "").takeIf { it.isNotBlank() }
} catch (_: Exception) {
    null
}

internal fun extractErrorMessage(body: String): String = try {
    JSONObject(body).optString("message", "").ifBlank { "Authentication rejected" }
} catch (_: Exception) {
    "Authentication rejected"
}

/**
 * In-process broadcast bus notifying foreground ViewModels when a background WorkManager worker
 * mutates Room tables so in-memory store caches re-hydrate immediately (preventing split-brain).
 */
object PurveyorSyncEventBus {
    private val _workerSynced = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val workerSynced: SharedFlow<String> = _workerSynced.asSharedFlow()

    fun notifyWorkerSynced(domain: String) {
        _workerSynced.tryEmit(domain)
    }
}

object PurveyorHttpClientFactory {
    fun create(
        baseUrl: String,
        tokenStore: TokenStore,
        deviceIdentityProvider: DeviceIdentityProvider,
        locationProvider: LocationProvider,
        timeClock: TimeAuthorityClock,
        eventBus: AuthEventBus,
    ): OkHttpClient {
        val bareRefreshClient = PurveyorApiConfig.createHttpClient()
        val authenticator = TokenAuthenticator(
            baseUrl = baseUrl,
            tokenStore = tokenStore,
            deviceIdentityProvider = deviceIdentityProvider,
            locationProvider = locationProvider,
            timeClock = timeClock,
            eventBus = eventBus,
            refreshHttpClient = bareRefreshClient,
        )
        return PurveyorApiConfig.createHttpClient().newBuilder()
            .addInterceptor(PurveyorAuthInterceptor(tokenStore, deviceIdentityProvider, eventBus))
            .authenticator(authenticator)
            .build()
    }

    /**
     * Builds an authenticated [OkHttpClient] for WorkManager background workers using
     * [EncryptedTokenStore] so workers always pick up fresh tokens and refresh expired JWTs
     * transparently without ever persisting bearer tokens in WorkManager's SQLite inputData.
     */
    fun createForBackgroundWorker(
        context: Context,
        baseUrl: String,
    ): Pair<OkHttpClient, StoredAuthSession?> {
        val appContext = context.applicationContext
        val tokenStore = EncryptedTokenStore.create(appContext)
        val deviceIdentityProvider = DeviceIdentityProvider.create(appContext)
        val locationProvider = LocationTracker(appContext)
        val timeClock = TimeAuthorityClock()
        val eventBus = AuthEventBus()
        val client = create(
            baseUrl = baseUrl,
            tokenStore = tokenStore,
            deviceIdentityProvider = deviceIdentityProvider,
            locationProvider = locationProvider,
            timeClock = timeClock,
            eventBus = eventBus,
        )
        return client to tokenStore.getSession()
    }
}
