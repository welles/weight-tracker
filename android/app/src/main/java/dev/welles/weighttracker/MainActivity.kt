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
import androidx.lifecycle.lifecycleScope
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
        restartOnNewConnection(container)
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
     * A new setup or a disconnect starts the app afresh: the screens' ViewModels of the old connection (kept by the
     * activity and its navigation) are cleared with the old task instead of reloading on every write. The first setup
     * needs no restart: there is nothing of an old connection yet.
     */
    private fun restartOnNewConnection(container: AppContainer) {
        lifecycleScope.launch {
            container.loaded.first { it }
            val started = container.config.value ?: container.config.first { it != null }
            container.config.first { it != started }
            val options = ActivityOptions.makeCustomAnimation(this@MainActivity, android.R.anim.fade_in, android.R.anim.fade_out)
            startActivity(Intent.makeRestartActivityTask(ComponentName(this@MainActivity, MainActivity::class.java)), options.toBundle())
        }
    }
}
