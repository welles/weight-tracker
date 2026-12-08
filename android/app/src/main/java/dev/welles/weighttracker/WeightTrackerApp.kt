package dev.welles.weighttracker

import android.app.Application
import dev.welles.weighttracker.data.ApiException
import dev.welles.weighttracker.data.CredentialStore
import dev.welles.weighttracker.data.Meta
import dev.welles.weighttracker.data.ServerConfig
import dev.welles.weighttracker.data.WeightTrackerApi
import dev.welles.weighttracker.update.Updater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Everything the screens share, created once (no DI framework needed for one app). */
class AppContainer(app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val credentials = CredentialStore(app)

    private val _config = MutableStateFlow<ServerConfig?>(null)

    /** The connection; null before the setup. */
    val config: StateFlow<ServerConfig?> = _config.asStateFlow()

    private val _loaded = MutableStateFlow(false)

    /** The saved connection has been read (until then the app shows nothing rather than the setup). */
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    val httpClient = WeightTrackerApi.client()

    val api = WeightTrackerApi(httpClient) { _config.value }

    val updater = Updater(app, scope, api, httpClient, BuildConfig.VERSION_CODE, enabled = !BuildConfig.DEBUG).also(Updater::register)

    private val _meta = MutableStateFlow<Meta?>(null)

    /** The server's version and whether the AI estimate is there; null until read. */
    val meta: StateFlow<Meta?> = _meta.asStateFlow()

    init {
        scope.launch {
            _config.value = credentials.load()
            _loaded.value = true
        }
    }

    /** Reads `/meta` (AI available, server version) and offers a newer app; quietly keeps the last value offline. */
    suspend fun refreshMeta() {
        try {
            val meta = api.meta()
            _meta.value = meta
            updater.offer(meta.app)
        } catch (_: ApiException) {
        }
    }

    /** Saves a tested connection and switches to it. */
    suspend fun connect(config: ServerConfig, meta: Meta) {
        credentials.save(config)
        _config.value = config
        _meta.value = meta
        updater.offer(meta.app)
    }

    suspend fun disconnect() {
        credentials.clear()
        _config.value = null
        _meta.value = null
    }

    // HOOK(notifications): the reminder settings (morning weight reminder time, persistent calories notification) and
    // their scheduler are created here, next to the api whose `changes` refresh the persistent notification.
}

class WeightTrackerApp : Application() {
    val container: AppContainer by lazy { AppContainer(this) }

    override fun onCreate() {
        super.onCreate()
        container // made now, so the saved connection is loaded early
    }
}
