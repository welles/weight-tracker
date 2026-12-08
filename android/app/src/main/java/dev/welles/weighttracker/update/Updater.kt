package dev.welles.weighttracker.update

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.provider.Settings
import androidx.core.net.toUri
import dev.welles.weighttracker.data.ApiException
import dev.welles.weighttracker.data.AppRelease
import dev.welles.weighttracker.data.WeightTrackerApi
import dev.welles.weighttracker.data.await
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/** Where the self-update stands. */
sealed interface UpdateState {
    data object Idle : UpdateState

    /** The server brings a newer app than this one. */
    data class Available(val release: AppRelease) : UpdateState

    data class Downloading(val release: AppRelease, val progress: Float) : UpdateState

    /** Handed to Android; it restarts the app when done. */
    data class Installing(val release: AppRelease) : UpdateState

    /**
     * Android wants the user to confirm (the first update, or when it does not allow updating without asking). Shown
     * at once when the app is in front; otherwise the banner offers it, as an app in the background may not open it.
     */
    data class NeedsConfirmation(val release: AppRelease, val confirm: Intent) : UpdateState

    data class Failed(val message: String) : UpdateState
}

/**
 * The app updates itself from the server: the image brings along the APK of its own commit
 * (`/api/v1/app/weight-tracker.apk`), and a newer `versionCode` than this app's is offered. The download is checked
 * against size and SHA-256 of `/meta` and must be this app's package; Android itself checks the signature.
 */
class Updater(
    private val context: Context,
    /** Lives as long as the app: a download goes on when the screen that started it is left. */
    private val scope: CoroutineScope,
    private val api: WeightTrackerApi,
    private val httpClient: OkHttpClient,
    private val currentVersionCode: Int,
    /** Debug builds have their own package and version 1: they never update to the release. */
    val enabled: Boolean,
) {
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val _dismissed = MutableStateFlow(0)

    /** The version whose offer was put off with "Später": hidden until the app starts again or a newer one comes. */
    val dismissed: StateFlow<Int> = _dismissed.asStateFlow()

    fun dismiss(release: AppRelease) {
        _dismissed.value = release.versionCode
    }

    private val apkFile get() = File(context.cacheDir, "update/weight-tracker.apk")

    /**
     * Asks the server for its app version. Quietly stays as it is when the server cannot be reached; a manual check
     * gets the error as result.
     * @return null on success, else the message.
     */
    suspend fun check(): String? {
        if (!enabled || busy) return null
        val release = try {
            api.meta().app
        } catch (e: ApiException) {
            return e.message
        }
        offer(release)
        return null
    }

    /** The server's app from a `/meta` read elsewhere: offered if newer than this one. */
    fun offer(release: AppRelease?) {
        if (!enabled || busy) return
        _state.value = if (release != null && release.versionCode > currentVersionCode) UpdateState.Available(release) else UpdateState.Idle
    }

    /** Android must allow this app to install apps (once, in the system settings). */
    fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    /** The system page where the user allows this app to install apps. */
    fun installPermissionIntent(): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private val busy
        get() = _state.value.let { it is UpdateState.Downloading || it is UpdateState.Installing || it is UpdateState.NeedsConfirmation }

    /** Downloads and installs [release] in the background; does nothing while an update is already under way. */
    fun downloadAndInstall(release: AppRelease) {
        synchronized(this) {
            if (busy) return
            _state.value = UpdateState.Downloading(release, 0f)
        }
        scope.launch {
            try {
                download(release)
                _state.value = UpdateState.Installing(release)
                install()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // IOException from the download or the checks, SecurityException or IllegalStateException from the installer.
                apkFile.delete()
                _state.value = UpdateState.Failed(e.message ?: "Update fehlgeschlagen")
            }
        }
    }

    private suspend fun download(release: AppRelease) {
        apkFile.parentFile!!.mkdirs()
        val digest = MessageDigest.getInstance("SHA-256")
        val response = try {
            httpClient.newCall(api.request(api.apkUrl()).build()).await()
        } catch (e: IOException) {
            throw IOException("Keine Verbindung zum Server", e)
        }
        withContext(Dispatchers.IO) {
            response.use {
                if (!it.isSuccessful) throw IOException("Download fehlgeschlagen (${it.code})")
                val total = release.size.takeIf { size -> size > 0 } ?: it.body.contentLength()
                it.body.byteStream().use { input ->
                    apkFile.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var done = 0L
                        var shown = -1
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            output.write(buffer, 0, n)
                            digest.update(buffer, 0, n)
                            done += n
                            val percent = if (total > 0) (done * 100 / total).toInt() else 0
                            if (percent != shown) {
                                shown = percent
                                _state.value = UpdateState.Downloading(release, (percent / 100f).coerceIn(0f, 1f))
                            }
                        }
                    }
                }
            }
            // A stale or truncated APK (a cache on the way, a dropped connection) must never reach the installer.
            if (apkFile.length() != release.size) throw IOException("Download unvollständig")
            val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
            if (!sha256.equals(release.sha256, ignoreCase = true)) throw IOException("Prüfsumme stimmt nicht")
            val archive = context.packageManager.getPackageArchiveInfo(apkFile.path, 0)
            if (archive?.packageName != context.packageName) throw IOException("Keine Weight-Tracker-APK")
        }
    }

    private suspend fun install() = withContext(Dispatchers.IO) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            setPackageSource(PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE)
            setSize(apkFile.length())
        }
        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                session.openWrite("weight-tracker.apk", 0, apkFile.length()).use { out ->
                    apkFile.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val intent = Intent(context, InstallResultReceiver::class.java).setPackage(context.packageName)
                // Mutable: the installer adds status and confirmation intent as extras.
                val pending = PendingIntent.getBroadcast(context, sessionId, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                session.commit(pending.intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(sessionId) }
            throw e
        }
    }

    /** Android asks for a confirmation: kept for the banner, in case it cannot be shown right away. */
    internal fun onConfirmationNeeded(confirm: Intent) {
        val release = (_state.value as? UpdateState.Installing)?.release ?: (_state.value as? UpdateState.NeedsConfirmation)?.release ?: return
        _state.value = UpdateState.NeedsConfirmation(release, confirm)
    }

    /** Opens Android's confirmation of the install (from the banner, with the app in front). */
    fun confirm(state: UpdateState.NeedsConfirmation) {
        _state.value = UpdateState.Installing(state.release)
        context.startActivity(Intent(state.confirm).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    internal fun onResult(status: Int, message: String?) {
        // Waiting for the user's confirmation; the result comes later.
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) return
        apkFile.delete()
        // On success Android restarts the app with the new version; there is nothing more to show.
        if (status == PackageInstaller.STATUS_SUCCESS) return
        val release = (_state.value as? UpdateState.Installing)?.release ?: (_state.value as? UpdateState.NeedsConfirmation)?.release
        _state.value = when {
            // Cancelled in Android's dialog: offer it again.
            status == PackageInstaller.STATUS_FAILURE_ABORTED && release != null -> UpdateState.Available(release)
            status == PackageInstaller.STATUS_FAILURE_CONFLICT -> UpdateState.Failed("Signatur passt nicht zur installierten App")
            else -> UpdateState.Failed(message ?: "Installation fehlgeschlagen")
        }
    }

    companion object {
        /** Set by the app, so the receiver reaches the one updater. It holds the application context only. */
        @SuppressLint("StaticFieldLeak")
        @Volatile
        internal var instance: Updater? = null

        fun register(updater: Updater) {
            instance = updater
        }
    }
}

/** Gets Android's answer to the install: a confirmation to show (first update), or the result. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            // Not exported: the intent comes from the system installer via our own PendingIntent.
            val confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) ?: return
            Updater.instance?.onConfirmationNeeded(confirm)
            // Android may refuse it while the app is in the background; the banner then offers it.
            runCatching { context.startActivity(Intent(confirm).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
        Updater.instance?.onResult(status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
    }
}
