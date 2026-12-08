package dev.welles.weighttracker.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Where the server is and the device's Cloudflare Access service token. Without client id/secret the Cloudflare
 * headers are left out (a local server in development).
 */
@Serializable
data class ServerConfig(
    val url: String,
    val clientId: String = "",
    val clientSecret: String = "",
) {
    /** The address as a URL, or null when it is not a valid http(s) address. */
    val baseUrl: HttpUrl? get() = url.trim().trimEnd('/').toHttpUrlOrNull()

    /** Encrypted: release builds connect only so (the token and the data would go over the network in plain text). */
    val isHttps: Boolean get() = baseUrl?.isHttps == true

    /** "weight.welles.app" */
    val host: String get() = baseUrl?.host ?: url

    /** Cloudflare Access headers of the service token (none without one). */
    fun accessHeaders(): Map<String, String> =
        if (clientId.isNotBlank() && clientSecret.isNotBlank()) {
            mapOf("CF-Access-Client-Id" to clientId.trim(), "CF-Access-Client-Secret" to clientSecret.trim())
        } else emptyMap()

    // Never print the secret (logs, crash reports).
    override fun toString() = "ServerConfig(url=$url, clientId=$clientId)"

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /**
         * The JSON of the web app's QR code or clipboard: `{"url": …, "clientId": …, "clientSecret": …}`. Null when it
         * is not that, or the url is no http(s) address.
         */
        fun parseSetupJson(text: String): ServerConfig? = runCatching {
            json.decodeFromString(serializer(), text.trim())
        }.getOrNull()
            ?.let { it.copy(url = it.url.trim().trimEnd('/'), clientId = it.clientId.trim(), clientSecret = it.clientSecret.trim()) }
            ?.takeIf { it.baseUrl != null }
    }
}
