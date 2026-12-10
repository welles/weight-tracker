package dev.welles.weighttracker.notify

import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.welles.weighttracker.WeightTrackerApp
import java.time.Instant
import java.time.LocalDate
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Runs [block] in the app's scope, within the time a receiver has (about 10 s). */
private fun BroadcastReceiver.handle(context: Context, block: suspend (Notifications) -> Unit) {
    val container = (context.applicationContext as WeightTrackerApp).container
    val pending = goAsync()
    container.scope.launch {
        try {
            withTimeoutOrNull(9.seconds) { block(container.notifications) }
        } finally {
            pending.finish()
        }
    }
}

/** The app's own alarms and notification actions (explicit intents only). */
class NotificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Notifications.ACTION_REMINDER_ALARM -> alarm(context, intent, Notifications.Alarm.Reminder)
            Notifications.ACTION_MIDNIGHT_ALARM -> alarm(context, intent, Notifications.Alarm.Midnight)
            Notifications.ACTION_MEAL_ALARM -> alarm(context, intent, Notifications.Alarm.Meal)
            Notifications.ACTION_ENTER_WEIGHT -> {
                // Without a readable day the answer still counts for today (and ends the reply's spinner).
                val date = intent.getStringExtra(Notifications.EXTRA_DATE)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Notifications.KEY_WEIGHT)
                handle(context) { it.enterWeight(date, text) }
            }
            Notifications.ACTION_CALORIES_DISMISSED -> handle(context) { it.refreshCalories() }
        }
    }

    private fun alarm(context: Context, intent: Intent, alarm: Notifications.Alarm) {
        val target = intent.getLongExtra(Notifications.EXTRA_TARGET, -1).takeIf { it >= 0 }?.let(Instant::ofEpochMilli)
        handle(context) { if (target != null) it.onAlarm(alarm, target) else it.restore() }
    }
}

/** Alarms are gone after a reboot or an update, and a new time or time zone moves the next one. */
class SystemEventReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED ->
                handle(context) { it.restore() }
        }
    }
}
