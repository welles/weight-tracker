package dev.welles.weighttracker

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.welles.weighttracker.estimate.sweepPhotos
import dev.welles.weighttracker.ui.AppNavigation
import dev.welles.weighttracker.ui.WeightTrackerTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as WeightTrackerApp).container
        if (savedInstanceState == null) {
            sweepPhotos(this)
            openToday(intent)
            // Alarms set again in case Android lost them (e.g. after a force stop).
            container.scope.launch { container.notifications.restore() }
        }
        restartOnNewConnection(container, savedInstanceState)
        setContent {
            WeightTrackerTheme {
                // The background and content color for everything, also the setup and the loading box outside the
                // Scaffold (else their text stays black in dark mode).
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    AppNavigation(container)
                }
            }
        }
    }

    /**
     * The connection the screens and their ViewModels belong to (a hash, not the secret), kept with the activity's
     * state; null while unknown, [NO_CONNECTION] before the first setup.
     */
    private var connection: String? = null
    private var restarting = false

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(CONNECTION, connection)
    }

    /**
     * A new setup or a disconnect starts the app afresh: the screens' ViewModels of the old connection (kept by the
     * activity and its navigation) are cleared with the old task instead of reloading on every write. The first setup
     * needs no restart: there is nothing of an old connection yet. Checked whenever the app is in front (a restart
     * from the background would be blocked), against the connection kept across a recreation.
     */
    private fun restartOnNewConnection(container: AppContainer, savedInstanceState: Bundle?) {
        connection = savedInstanceState?.getString(CONNECTION)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                container.loaded.first { it }
                container.config.collect { config ->
                    val current = config?.hashCode()?.toString() ?: NO_CONNECTION
                    val known = connection
                    if (known == null || known == NO_CONNECTION) {
                        connection = current
                    } else if (current != known && !restarting) {
                        restarting = true
                        val options = ActivityOptions.makeCustomAnimation(this@MainActivity, android.R.anim.fade_in, android.R.anim.fade_out)
                        startActivity(Intent.makeRestartActivityTask(ComponentName(this@MainActivity, MainActivity::class.java)), options.toBundle())
                    }
                }
            }
        }
    }


    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openToday(intent)
    }

    override fun onStart() {
        super.onStart()
        // Back in front: entries of the web app may have changed today's calories.
        val container = (application as WeightTrackerApp).container
        container.scope.launch { container.notifications.refreshCalories() }
    }

    /** A notification was tapped: show today, or enter a dish for today. */
    private fun openToday(intent: Intent) {
        val container = (application as WeightTrackerApp).container
        // Reopened from the recent apps with the notification's intent: that tap was handled back then.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        if (intent.getBooleanExtra(EXTRA_OPEN_TODAY, false)) container.openToday.value = true
        if (intent.getBooleanExtra(EXTRA_ADD_MEAL, false)) {
            // Its action button does not take it away by itself, unlike a tap on the notification.
            container.notifications.dismissMealReminder()
            // Without a server the setup shows: a dish would be entered only later, out of the blue.
            container.scope.launch { if (container.awaitConfig() != null) container.addMeal.value = true }
        }
    }

    companion object {
        const val EXTRA_OPEN_TODAY = "open_today"
        const val EXTRA_ADD_MEAL = "add_meal"
        private const val CONNECTION = "connection"
        private const val NO_CONNECTION = ""
    }
}
