package com.purveyor.ops.network

import com.purveyor.ops.security.StoredAuthSession
import com.purveyor.ops.security.SubjectRole
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException

data class ServerTimeAuthorityResult(
    val serverTimeUtc: String,
    val serverEpochMs: Long,
)

data class QrChallengeResult(
    val challengeId: String,
    val assetId: String,
    val role: SubjectRole,
    val channel: String,
    val expiresAt: String,
    val serverIssuedAt: String,
    val debugOtp: String?,
    val resendAvailableAt: String? = null,
    val deliveryStatus: String? = null,
    val deliveryProvider: String? = null,
)

data class LoginLocationInput(
    val lat: Double = -1.286389,
    val lng: Double = 36.817223,
    val accuracyM: Double = 25.0,
    val isMockLocation: Boolean = false,
)

class PurveyorApiException(
    val httpStatus: Int,
    val errorCode: String,
    override val message: String,
    val details: Map<String, String> = emptyMap(),
) : IOException("[$errorCode] $message (HTTP $httpStatus)")

/**
 * Live OkHttp authentication & time-authority client for `backend.devartist.art`:
 * - `GET /time/authority`
 * - `POST /auth/technician/login`
 * - `POST /auth/qr/challenge`
 * - `POST /auth/qr/verify`
 */
class OkHttpAuthApiClient(
    private val baseUrl: String = PurveyorApiConfig.DEFAULT_BASE_URL,
    private val client: OkHttpClient = PurveyorApiConfig.createHttpClient(),
) {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val normalizedBase = baseUrl.trimEnd('/')

    fun fetchTimeAuthority(): Result<ServerTimeAuthorityResult> = runCatching {
        val request = Request.Builder()
            .url("$normalizedBase/time/authority")
            .get()
            .build()

        client.newCall(request).execute().use { response ->
            val bodyText = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw parseApiError(response.code, bodyText, "Unable to reach time authority")
            }
            val json = JSONObject(bodyText)
            ServerTimeAuthorityResult(
                serverTimeUtc = json.getString("server_time_utc"),
                serverEpochMs = json.getLong("server_epoch_ms"),
            )
        }
    }

    fun loginTechnician(
        username: String,
        password: String,
        deviceId: String,
        appVersion: String = "1.0.0",
        location: LoginLocationInput = LoginLocationInput(),
        deviceTimestampIso: String? = null,
        monotonicElapsedMs: Long? = null,
    ): Result<StoredAuthSession> = runCatching {
        val locJson = JSONObject()
            .put("lat", location.lat)
            .put("lng", location.lng)
            .put("accuracy_m", location.accuracyM)
            .put("is_mock_location", location.isMockLocation)

        val payload = JSONObject()
            .put("username", username.trim())
            .put("password", password)
            .put("device_id", deviceId)
            .put("app_version", appVersion)
            .put("location", locJson)
        if (!deviceTimestampIso.isNullOrBlank()) {
            payload.put("device_timestamp", deviceTimestampIso)
        }
        if (monotonicElapsedMs != null) {
            payload.put("monotonic_elapsed_ms", monotonicElapsedMs)
        }

        val request = Request.Builder()
            .url("$normalizedBase/auth/technician/login")
            .header("X-Device-Id", deviceId)
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()

        client.newCall(request).execute().use { response ->
            val bodyText = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw parseApiError(response.code, bodyText, "Technician login rejected")
            }
            parseAuthTokenResponse(JSONObject(bodyText), fallbackDeviceId = deviceId)
        }
    }

    fun requestQrChallenge(
        qrTokenId: String,
        assetId: String,
        contact: String,
        channel: String = "sms",
    ): Result<QrChallengeResult> = runCatching {
        val payload = JSONObject()
            .put("qr_token_id", qrTokenId.trim())
            .put("asset_id", assetId.trim())
            .put("contact", contact.trim())
            .put("channel", channel)

        val request = Request.Builder()
            .url("$normalizedBase/auth/qr/challenge")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()

        client.newCall(request).execute().use { response ->
            val bodyText = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw parseApiError(response.code, bodyText, "QR OTP challenge failed")
            }
            val json = JSONObject(bodyText)
            QrChallengeResult(
                challengeId = json.getString("challenge_id"),
                assetId = json.getString("asset_id"),
                role = SubjectRole.fromWireName(json.getString("role")),
                channel = json.optString("channel", channel),
                expiresAt = json.optString("expires_at", ""),
                serverIssuedAt = json.optString("server_issued_at", ""),
                debugOtp = json.optString("debug_otp").takeIf { it.isNotBlank() && it != "null" },
                resendAvailableAt = json.optString("resend_available_at").takeIf { it.isNotBlank() && it != "null" },
                deliveryStatus = json.optString("delivery_status").takeIf { it.isNotBlank() && it != "null" },
                deliveryProvider = json.optString("delivery_provider").takeIf { it.isNotBlank() && it != "null" },
            )
        }
    }

    fun verifyQrChallenge(
        challengeId: String,
        otpCode: String,
        location: LoginLocationInput = LoginLocationInput(),
        deviceTimestampIso: String? = null,
        monotonicElapsedMs: Long? = null,
    ): Result<StoredAuthSession> = runCatching {
        val locJson = JSONObject()
            .put("lat", location.lat)
            .put("lng", location.lng)
            .put("accuracy_m", location.accuracyM)
            .put("is_mock_location", location.isMockLocation)

        val payload = JSONObject()
            .put("challenge_id", challengeId.trim())
            .put("otp_code", otpCode.trim())
            .put("location", locJson)
        if (!deviceTimestampIso.isNullOrBlank()) {
            payload.put("device_timestamp", deviceTimestampIso)
        }
        if (monotonicElapsedMs != null) {
            payload.put("monotonic_elapsed_ms", monotonicElapsedMs)
        }

        val request = Request.Builder()
            .url("$normalizedBase/auth/qr/verify")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()

        client.newCall(request).execute().use { response ->
            val bodyText = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw parseApiError(response.code, bodyText, "OTP verification failed")
            }
            parseAuthTokenResponse(JSONObject(bodyText), fallbackDeviceId = null)
        }
    }

    private fun parseAuthTokenResponse(
        json: JSONObject,
        fallbackDeviceId: String?,
    ): StoredAuthSession {
        val roleWire = json.optString("role").ifBlank { json.optString("subject_type", "Technician") }
        val deviceId = json.optString("device_id")
            .takeIf { it.isNotBlank() && it != "null" }
            ?: fallbackDeviceId
        val scopedAssetId = json.optString("scoped_asset_id")
            .takeIf { it.isNotBlank() && it != "null" }
        val serverIssuedAt = json.optString("server_issued_at")
            .takeIf { it.isNotBlank() && it != "null" }
        val siteLat = if (json.isNull("site_lat")) null else json.optDouble("site_lat").takeIf { !it.isNaN() }
        val siteLng = if (json.isNull("site_lng")) null else json.optDouble("site_lng").takeIf { !it.isNaN() }
        val parsedGeofenceRadius = if (json.isNull("geofence_radius_m")) {
            null
        } else {
            json.optDouble("geofence_radius_m").takeIf { !it.isNaN() && it > 0.0 }
        }

        return StoredAuthSession(
            sessionId = json.getString("session_id"),
            subjectId = json.getString("subject_id"),
            role = SubjectRole.fromWireName(roleWire),
            accessToken = json.getString("access_token"),
            refreshToken = json.getString("refresh_token"),
            deviceId = deviceId,
            scopedAssetId = scopedAssetId,
            boundSiteLat = siteLat,
            boundSiteLng = siteLng,
            geofenceRadiusMeters = parsedGeofenceRadius ?: if (scopedAssetId != null) 200.0 else null,
            serverIssuedAtIso = serverIssuedAt,
        )
    }

    private fun parseApiError(status: Int, bodyText: String, fallbackMessage: String): PurveyorApiException {
        return runCatching {
            val json = JSONObject(bodyText)
            val code = json.optString("error_code").ifBlank { "HTTP_$status" }
            val msg = json.optString("message")
                .ifBlank { json.optString("detail") }
                .ifBlank { fallbackMessage }
            val detailsMap = mutableMapOf<String, String>()
            val detailsObj = json.optJSONObject("details")
            if (detailsObj != null) {
                val keys = detailsObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val v = detailsObj.opt(key)
                    if (v != null && v != JSONObject.NULL) {
                        detailsMap[key] = v.toString()
                    }
                }
            }
            for (
                extraKey in listOf(
                    "retry_after_seconds",
                    "distance_m",
                    "distance_from_site_m",
                    "effective_distance_m",
                    "allowed_radius_m",
                    "geofence_radius_m",
                    "site_lat",
                    "site_lng",
                    "device_lat",
                    "device_lng",
                    "accuracy_m",
                    "resend_available_at",
                )
            ) {
                if (!json.isNull(extraKey) && json.has(extraKey)) {
                    detailsMap.putIfAbsent(extraKey, json.opt(extraKey)?.toString().orEmpty())
                }
            }
            PurveyorApiException(status, code, msg, detailsMap)
        }.getOrElse {
            PurveyorApiException(status, "HTTP_$status", fallbackMessage)
        }
    }
}
