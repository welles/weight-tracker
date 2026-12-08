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
        if (savedInstanceState == null) sweepPhotos(this)
        restartOnNewConnection(container, savedInstanceState)
        // HOOK(notifications): the reminder's "enter weight" action opens the app here with an intent extra; read it
        // and open the weight entry of today.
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

    private companion object {
        const val CONNECTION = "connection"
        const val NO_CONNECTION = ""
    }
}
