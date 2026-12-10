package com.purveyor.ops.security

import android.content.Context
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

enum class SubjectRole(val wireName: String) {
    TECHNICIAN("Technician"),
    OPERATOR("Operator"),
    CLIENT_SIGNER("Client_Signer");

    companion object {
        fun fromWireName(value: String): SubjectRole =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) }
                ?: throw IllegalArgumentException("Unknown Purveyor role: $value")
    }
}

data class StoredAuthSession(
    val sessionId: String,
    val subjectId: String,
    val role: SubjectRole,
    val accessToken: String,
    val refreshToken: String,
    val deviceId: String? = null,
    val scopedAssetId: String? = null,
    val boundSiteLat: Double? = null,
    val boundSiteLng: Double? = null,
    val geofenceRadiusMeters: Double? = null,
    val serverIssuedAtIso: String? = null,
) {
    val isMachineScoped: Boolean
        get() = role == SubjectRole.OPERATOR || role == SubjectRole.CLIENT_SIGNER
}

/**
 * Security events emitted by [com.purveyor.ops.network.TokenAuthenticator] so the app UI
 * can immediately route to re-authentication or a locked on-site sign-off state.
 */
sealed interface AuthSessionEvent {
    data class DeviceRevoked(val reason: String) : AuthSessionEvent
    data class OutsideGeofence(val assetId: String?, val reason: String) : AuthSessionEvent
    data class RefreshReuseDetected(val reason: String) : AuthSessionEvent
    data class SessionExpired(val reason: String) : AuthSessionEvent
}

class AuthEventBus {
    private val _events = MutableSharedFlow<AuthSessionEvent>(replay = 1, extraBufferCapacity = 8)
    val events: SharedFlow<AuthSessionEvent> = _events.asSharedFlow()

    fun emit(event: AuthSessionEvent) {
        _events.tryEmit(event)
    }
}

interface TokenStore {
    fun getSession(): StoredAuthSession?
    fun saveSession(session: StoredAuthSession)
    fun clearSession()
}

/**
 * Encrypted token store backed by Android Keystore / EncryptedSharedPreferences
 * (or [InMemoryKeyValueStore] in JVM unit tests).
 */
class EncryptedTokenStore(
    private val store: SecureKeyValueStore,
) : TokenStore {

    companion object {
        private const val K_SESSION_ID = "session_id"
        private const val K_SUBJECT_ID = "subject_id"
        private const val K_ROLE = "role"
        private const val K_ACCESS_TOKEN = "access_token"
        private const val K_REFRESH_TOKEN = "refresh_token"
        private const val K_DEVICE_ID = "device_id"
        private const val K_SCOPED_ASSET_ID = "scoped_asset_id"
        private const val K_BOUND_LAT = "bound_lat"
        private const val K_BOUND_LNG = "bound_lng"
        private const val K_RADIUS_M = "geofence_radius_m"
        private const val K_SERVER_ISSUED_AT = "server_issued_at"

        fun create(context: Context): EncryptedTokenStore {
            return EncryptedTokenStore(
                EncryptedPrefsKeyValueStore(context, "purveyor_auth_tokens"),
            )
        }
    }

    @Synchronized
    override fun getSession(): StoredAuthSession? {
        val sessionId = store.getString(K_SESSION_ID) ?: return null
        val subjectId = store.getString(K_SUBJECT_ID) ?: return null
        val roleWire = store.getString(K_ROLE) ?: return null
        val accessToken = store.getString(K_ACCESS_TOKEN) ?: return null
        val refreshToken = store.getString(K_REFRESH_TOKEN) ?: return null
        return StoredAuthSession(
            sessionId = sessionId,
            subjectId = subjectId,
            role = SubjectRole.fromWireName(roleWire),
            accessToken = accessToken,
            refreshToken = refreshToken,
            deviceId = store.getString(K_DEVICE_ID),
            scopedAssetId = store.getString(K_SCOPED_ASSET_ID),
            boundSiteLat = store.getString(K_BOUND_LAT)?.toDoubleOrNull(),
            boundSiteLng = store.getString(K_BOUND_LNG)?.toDoubleOrNull(),
            geofenceRadiusMeters = store.getString(K_RADIUS_M)?.toDoubleOrNull(),
            serverIssuedAtIso = store.getString(K_SERVER_ISSUED_AT),
        )
    }

    @Synchronized
    override fun saveSession(session: StoredAuthSession) {
        store.putString(K_SESSION_ID, session.sessionId)
        store.putString(K_SUBJECT_ID, session.subjectId)
        store.putString(K_ROLE, session.role.wireName)
        store.putString(K_ACCESS_TOKEN, session.accessToken)
        store.putString(K_REFRESH_TOKEN, session.refreshToken)
        putOrRemove(K_DEVICE_ID, session.deviceId)
        putOrRemove(K_SCOPED_ASSET_ID, session.scopedAssetId)
        putOrRemove(K_BOUND_LAT, session.boundSiteLat?.toString())
        putOrRemove(K_BOUND_LNG, session.boundSiteLng?.toString())
        putOrRemove(K_RADIUS_M, session.geofenceRadiusMeters?.toString())
        putOrRemove(K_SERVER_ISSUED_AT, session.serverIssuedAtIso)
    }

    @Synchronized
    override fun clearSession() {
        store.clear()
    }

    private fun putOrRemove(key: String, value: String?) {
        if (value == null) store.remove(key) else store.putString(key, value)
    }
}
