package ai.silksocial.app.data.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

private val Context.dataStore by preferencesDataStore(name = "settings")

class SettingsRepository(private val context: Context, scope: CoroutineScope) {
    private val key = stringPreferencesKey("app_settings")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val mutex = Mutex()

    private val flow = context.dataStore.data.map { prefs ->
        prefs[key]?.let { runCatching { json.decodeFromString(AppSettings.serializer(), it) }.getOrNull() }
            ?: AppSettings()
    }

    /** Loaded synchronously once at startup so that navigation can pick the start destination. */
    val state: StateFlow<AppSettings> = flow.stateIn(scope, SharingStarted.Eagerly, runBlocking { flow.first() })

    val current: AppSettings get() = state.value

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        mutex.withLock {
            context.dataStore.edit { prefs ->
                val old = prefs[key]?.let { runCatching { json.decodeFromString(AppSettings.serializer(), it) }.getOrNull() }
                    ?: AppSettings()
                prefs[key] = json.encodeToString(AppSettings.serializer(), transform(old))
            }
        }
    }
}

/** API keys are kept out of DataStore in encrypted preferences, one per provider. */
class SecureKeyStore(context: Context) {
    private val prefs: SharedPreferences = runCatching {
        val master = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            context, "secure_keys", master,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }.getOrElse { context.getSharedPreferences("secure_keys_fallback", Context.MODE_PRIVATE) }

    fun get(providerId: String): String = prefs.getString("key_$providerId", "") ?: ""

    fun set(providerId: String, value: String) {
        prefs.edit().putString("key_$providerId", value.trim()).apply()
    }
}
