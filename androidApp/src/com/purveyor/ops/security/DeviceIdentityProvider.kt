package com.purveyor.ops.security

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.security.GeneralSecurityException
import java.util.UUID

/**
 * Simple persistent key-value abstraction so [DeviceIdentityProvider] and [TokenStore]
 * can be backed by Android EncryptedSharedPreferences in production and an in-memory map in JVM tests.
 */
interface SecureKeyValueStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
    fun clear()
}

@Suppress("DEPRECATION")
class EncryptedPrefsKeyValueStore(
    private val context: Context,
    private val fileName: String = "purveyor_secure_prefs",
) : SecureKeyValueStore {

    private val prefs: SharedPreferences by lazy {
        val appContext = context.applicationContext
        try {
            createEncryptedPrefs(appContext)
        } catch (_: GeneralSecurityException) {
            // Keystore key invalidated or AEADBadTagException after restore/OEM reset:
            // wipe corrupted encrypted store and re-initialize cleanly so user can re-auth.
            appContext.deleteSharedPreferences(fileName)
            createEncryptedPrefs(appContext)
        } catch (_: IOException) {
            appContext.deleteSharedPreferences(fileName)
            createEncryptedPrefs(appContext)
        }
    }

    private fun createEncryptedPrefs(appContext: Context): SharedPreferences {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            appContext,
            fileName,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }

    override fun clear() {
        prefs.edit().clear().apply()
    }
}

class InMemoryKeyValueStore : SecureKeyValueStore {
    private val map = LinkedHashMap<String, String>()

    @Synchronized
    override fun getString(key: String): String? = map[key]

    @Synchronized
    override fun putString(key: String, value: String) {
        map[key] = value
    }

    @Synchronized
    override fun remove(key: String) {
        map.remove(key)
    }

    @Synchronized
    override fun clear() {
        map.clear()
    }
}

data class DeviceMetadata(
    val deviceId: String,
    val manufacturer: String,
    val model: String,
    val osVersion: String,
    val sdkInt: Int,
    val appVersion: String,
    val platform: String = "Android",
)

/**
 * Generates and persists a stable install/device identifier for Purveyor Technician device
 * enrollment and attaches `X-Device-Id` headers to technician API calls.
 */
class DeviceIdentityProvider(
    private val store: SecureKeyValueStore,
    private val appVersion: String = "1.0.0",
    private val manufacturerProvider: () -> String = { Build.MANUFACTURER ?: "Unknown" },
    private val modelProvider: () -> String = { Build.MODEL ?: "Android" },
    private val osVersionProvider: () -> String = { Build.VERSION.RELEASE ?: "Unknown" },
    private val sdkIntProvider: () -> Int = { Build.VERSION.SDK_INT },
) {
    companion object {
        private const val KEY_DEVICE_ID = "purveyor_install_device_id"
        const val HEADER_DEVICE_ID = "X-Device-Id"
        const val HEADER_APP_VERSION = "X-App-Version"

        fun create(context: Context, appVersion: String = "1.0.0"): DeviceIdentityProvider {
            return DeviceIdentityProvider(
                store = EncryptedPrefsKeyValueStore(context, "purveyor_device_identity"),
                appVersion = appVersion,
            )
        }
    }

    @Synchronized
    fun getOrCreateDeviceId(): String {
        val existing = store.getString(KEY_DEVICE_ID)
        if (!existing.isNullOrBlank()) {
            return existing
        }
        val generated = "purv-and-${UUID.randomUUID()}"
        store.putString(KEY_DEVICE_ID, generated)
        return generated
    }

    fun getDeviceMetadata(): DeviceMetadata {
        return DeviceMetadata(
            deviceId = getOrCreateDeviceId(),
            manufacturer = manufacturerProvider(),
            model = modelProvider(),
            osVersion = osVersionProvider(),
            sdkInt = sdkIntProvider(),
            appVersion = appVersion,
        )
    }

    /**
     * OkHttp interceptor that attaches `X-Device-Id` and `X-App-Version` headers when a
     * Technician session is active (or when forced for pre-login technician requests).
     */
    fun createDeviceHeaderInterceptor(
        shouldAttachDeviceId: () -> Boolean = { true },
    ): Interceptor = Interceptor { chain ->
        val original = chain.request()
        if (!shouldAttachDeviceId()) {
            return@Interceptor chain.proceed(original)
        }
        val builder = original.newBuilder()
        if (original.header(HEADER_DEVICE_ID) == null) {
            builder.header(HEADER_DEVICE_ID, getOrCreateDeviceId())
        }
        if (original.header(HEADER_APP_VERSION) == null) {
            builder.header(HEADER_APP_VERSION, appVersion)
        }
        chain.proceed(builder.build())
    }
}
