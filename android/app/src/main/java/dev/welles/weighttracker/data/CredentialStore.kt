package dev.welles.weighttracker.data

import android.content.Context
import android.util.Base64
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

private val Context.credentialsStore by preferencesDataStore(name = "credentials")

/**
 * Server URL and service token, encrypted with Tink (AES-256-GCM) under a key protected by the Android Keystore.
 * Excluded from backup and device transfer (res/xml/data_extraction_rules.xml; keep the names in sync). The names
 * must not change, or an existing setup is lost.
 */
class CredentialStore(private val context: Context) {
    private val key = stringPreferencesKey("config")
    private val json = Json { ignoreUnknownKeys = true }

    private val aead: Aead by lazy {
        AeadConfig.register()
        AndroidKeysetManager.Builder()
            .withSharedPref(context, "wt_keyset", "wt_keyset_prefs")
            .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
            .withMasterKeyUri("android-keystore://wt_credentials_master_key")
            .build()
            .keysetHandle
            .getPrimitive(RegistryConfiguration.get(), Aead::class.java)
    }

    /** The saved connection; null before the setup, or when it cannot be decrypted any more (then set up again). */
    suspend fun load(): ServerConfig? = withContext(Dispatchers.IO) {
        val encrypted = context.credentialsStore.data.first()[key] ?: return@withContext null
        runCatching {
            val plain = aead.decrypt(Base64.decode(encrypted, Base64.NO_WRAP), ASSOCIATED)
            json.decodeFromString(ServerConfig.serializer(), plain.decodeToString())
        }.getOrNull()
    }

    suspend fun save(config: ServerConfig) = withContext(Dispatchers.IO) {
        val plain = json.encodeToString(ServerConfig.serializer(), config).encodeToByteArray()
        val encrypted = Base64.encodeToString(aead.encrypt(plain, ASSOCIATED), Base64.NO_WRAP)
        context.credentialsStore.edit { it[key] = encrypted }
    }

    suspend fun clear() {
        context.credentialsStore.edit { it.remove(key) }
    }

    private companion object {
        val ASSOCIATED = "dev.welles.weighttracker.credentials".encodeToByteArray()
    }
}
