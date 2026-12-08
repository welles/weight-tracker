package dev.welles.weighttracker

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import dev.welles.weighttracker.estimate.sweepPhotos
import dev.welles.weighttracker.ui.AppNavigation
import dev.welles.weighttracker.ui.WeightTrackerTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as WeightTrackerApp).container
        if (savedInstanceState == null) sweepPhotos(this)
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
}
