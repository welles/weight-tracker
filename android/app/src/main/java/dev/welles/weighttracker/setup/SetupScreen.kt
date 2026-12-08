package dev.welles.weighttracker.setup

import android.content.Context
import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.MonitorWeight
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import dev.welles.weighttracker.AppContainer
import dev.welles.weighttracker.BuildConfig
import dev.welles.weighttracker.data.ApiException
import dev.welles.weighttracker.data.ServerConfig
import dev.welles.weighttracker.ui.BaseViewModel
import java.security.GeneralSecurityException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

/** Google code scanner (Play services): no camera permission needed. Without Play services the JSON paste remains. */
private suspend fun scanQr(context: Context): String? = suspendCancellableCoroutine { cont ->
    val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
    GmsBarcodeScanning.getClient(context, options).startScan()
        .addOnSuccessListener { cont.resume(it.rawValue) }
        .addOnCanceledListener { cont.resume(null) }
        .addOnFailureListener {
            // INTERNAL is what leaving the scanner by back looks like: treated as cancel, but logged.
            if ((it as? MlKitException)?.errorCode == MlKitException.INTERNAL) {
                Log.w("Setup", "Scanner returned without a code", it)
                cont.resume(null)
            } else cont.resumeWithException(it)
        }
}

class SetupViewModel(private val container: AppContainer) : BaseViewModel() {
    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    // An event, not a callback: after a rotation during the test, the screen that is there then must react.
    private val _connected = Channel<Unit>(Channel.CONFLATED)

    /** The connection was tested and saved. */
    val connected: Flow<Unit> = _connected.receiveAsFlow()

    fun fail(message: String) {
        _error.value = message
    }

    /** Tests the connection with the token and saves it only when the server answers. */
    fun connect(config: ServerConfig) {
        if (_busy.value) return
        // Debug builds may use a local server over plain HTTP (debug manifest).
        if (!config.isHttps && !BuildConfig.DEBUG) {
            _error.value = "Die Adresse muss mit https:// beginnen."
            return
        }
        viewModelScope.launch {
            _busy.value = true
            _error.value = null
            try {
                val meta = container.api.withConfig(config).meta()
                container.connect(config, meta)
                _connected.trySend(Unit)
            } catch (e: ApiException) {
                _error.value = e.message
            } catch (_: GeneralSecurityException) {
                _error.value = "Die Zugangsdaten konnten nicht sicher gespeichert werden."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The storage (DataStore, Keystore) failed otherwise: a message rather than a crash.
                Log.w("Setup", "Connection could not be saved", e)
                _error.value = "Die Zugangsdaten konnten nicht gespeichert werden."
            } finally {
                _busy.value = false
            }
        }
    }
}

/**
 * First start or new setup: the web app's settings show a QR code per device ("Geräte verbinden") with the setup JSON
 * `{"url", "clientId", "clientSecret"}`; scanned or pasted, it is tested and saved encrypted. [onCancel] when there
 * is a connection already to go back to.
 */
@Composable
fun SetupScreen(container: AppContainer, onDone: () -> Unit, onCancel: (() -> Unit)? = null) {
    // The first setup and a new one apart: the first one's "connected" must not end a later new setup.
    val vm = viewModel(key = if (onCancel == null) "setup" else "resetup") { SetupViewModel(container) }
    val busy by vm.busy.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var pasting by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val done by rememberUpdatedState(onDone)
    LaunchedEffect(vm) { vm.connected.collect { done() } }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        Icon(Icons.Outlined.MonitorWeight, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary)
        Text("Weight Tracker verbinden", style = MaterialTheme.typography.headlineSmall)
        Text(
            "In der Web-App unter Einstellungen › Geräte verbinden den QR-Code dieses Geräts scannen oder die Konfiguration kopieren und hier einfügen.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Button(
            onClick = {
                scope.launch {
                    val text = try {
                        scanQr(context)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        vm.fail("QR-Scanner nicht verfügbar: ${e.message ?: e::class.simpleName}")
                        null
                    } ?: return@launch
                    ServerConfig.parseSetupJson(text)?.let { vm.connect(it) } ?: vm.fail("Der QR-Code enthält keine Weight-Tracker-Konfiguration.")
                }
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Outlined.QrCodeScanner, null, Modifier.size(ButtonDefaults.IconSize))
            Text("QR-Code scannen", Modifier.padding(start = 8.dp))
        }
        OutlinedButton(onClick = { pasting = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Outlined.ContentPaste, null, Modifier.size(ButtonDefaults.IconSize))
            Text("Einfügen", Modifier.padding(start = 8.dp))
        }
        if (onCancel != null) TextButton(onClick = onCancel, enabled = !busy) { Text("Abbrechen") }
        if (busy) CircularProgressIndicator(Modifier.size(32.dp))
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center) }
    }

    if (pasting) {
        var json by remember { mutableStateOf("") }
        var invalid by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { pasting = false },
            title = { Text("Konfiguration einfügen") },
            text = {
                OutlinedTextField(
                    json, { json = it; invalid = false }, label = { Text("JSON") }, minLines = 4, modifier = Modifier.fillMaxWidth(),
                    isError = invalid, supportingText = { if (invalid) Text("Keine gültige Konfiguration") },
                    // It holds the client secret: the keyboard should neither learn nor suggest it.
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val config = ServerConfig.parseSetupJson(json)
                    if (config != null) {
                        pasting = false
                        vm.connect(config)
                    } else invalid = true
                }, enabled = json.isNotBlank()) { Text("Verbinden") }
            },
            dismissButton = { TextButton(onClick = { pasting = false }) { Text("Abbrechen") } },
        )
    }
}
