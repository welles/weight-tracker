package dev.welles.weighttracker

import android.app.Application
import android.util.Log
import dev.welles.weighttracker.data.ApiException
import dev.welles.weighttracker.data.CredentialStore
import dev.welles.weighttracker.data.Meta
import dev.welles.weighttracker.data.ServerConfig
import dev.welles.weighttracker.data.WeightTrackerApi
import dev.welles.weighttracker.notify.Notifications
import dev.welles.weighttracker.update.Updater
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Everything the screens share, created once (no DI framework needed for one app). */
class AppContainer(app: Application) {
    /**
     * Lives as long as the app. Receivers, workers and the notifications launch into it from the background, where an
     * unexpected error (storage, a revoked permission) must not take the process down: it is logged.
     */
    val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, e -> Log.e("WeightTracker", "Background work failed", e) },
    )
    private val credentials = CredentialStore(app)

    private val _config = MutableStateFlow<ServerConfig?>(null)

    /** The connection; null before the setup. */
    val config: StateFlow<ServerConfig?> = _config.asStateFlow()

    private val _loaded = MutableStateFlow(false)

    /** The saved connection has been read (until then the app shows nothing rather than the setup). */
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    val httpClient = WeightTrackerApi.client()

    val api = WeightTrackerApi(httpClient) { _config.value }

    val updater = Updater(app, scope, api, httpClient, BuildConfig.VERSION_CODE, enabled = !BuildConfig.DEBUG && BuildConfig.SELF_UPDATE).also(Updater::register)

    private val _meta = MutableStateFlow<Meta?>(null)

    /** The server's version and whether the AI estimate is there; null until read. */
    val meta: StateFlow<Meta?> = _meta.asStateFlow()

    /** The morning reminder, the meal reminders and the "calories today" notification; the last follows every write of the app. */
    val notifications = Notifications(app, this)

    /** A notification asked to show today's day; the main screen does and resets it. */
    val openToday = MutableStateFlow(false)

    /** The meal reminder asked to enter a dish for today; the main screen does and resets it. */
    val addMeal = MutableStateFlow(false)

    init {
        scope.launch {
            _config.value = credentials.load()
            _loaded.value = true
        }
        scope.launch { api.changes.collect { notifications.onChange(it) } }
    }

    /** The connection once it has been read (for receivers and workers, which may start before). */
    suspend fun awaitConfig(): ServerConfig? {
        loaded.first { it }
        return config.value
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
        // A meal reminder tapped for the old server is not carried over to the new one.
        addMeal.value = false
        _config.value = config
        _meta.value = meta
        updater.offer(meta.app)
        scope.launch { notifications.refreshCalories() }
    }

    suspend fun disconnect() {
        credentials.clear()
        _config.value = null
        _meta.value = null
        addMeal.value = false
        notifications.onDisconnect()
    }
}

class WeightTrackerApp : Application() {
    val container: AppContainer by lazy { AppContainer(this) }

    override fun onCreate() {
        super.onCreate()
        container // made now, so the saved connection is loaded early
    }
}
