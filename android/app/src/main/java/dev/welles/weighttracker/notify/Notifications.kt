package dev.welles.weighttracker.notify

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.util.Log
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import dev.welles.weighttracker.AppContainer
import dev.welles.weighttracker.MainActivity
import dev.welles.weighttracker.R
import dev.welles.weighttracker.data.ApiException
import dev.welles.weighttracker.data.Change
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The morning weight reminder (with entry right in the notification), the reminders to enter the dishes and the
 * persistent "calories today" notification: their settings, alarms and the notifications themselves. Purely online
 * like the app: what the server does not confirm is not shown as done.
 */
class Notifications(private val context: Context, private val container: AppContainer) {
    private val settings = NotificationSettings(context)
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val reminderLock = Mutex()
    private val caloriesLock = Mutex()

    /** An edit of the meal reminders and the alarm it sets, against one set from an older state meanwhile. */
    private val mealLock = Mutex()

    val prefs: Flow<NotificationPrefs> = settings.prefs

    init {
        // The first calories channel was LOW, with an icon in the status bar. An existing channel's importance
        // cannot be lowered reliably, so the quieter one has a new id and the old one goes. One the user blocked in
        // the system settings stays off: as the app's own switch, not as a blocked new channel, which unblocked
        // would come back at the system's default importance instead of MIN. Null once deleted, so only the first
        // start after the update counts; written before anything can read the setting and show the notification.
        // A storage error must not take the start down: the old channel then stays, and the next start tries again.
        val migrated = manager.getNotificationChannel(OLD_CHANNEL_CALORIES)?.importance != NotificationManager.IMPORTANCE_NONE ||
            try {
                runBlocking { settings.setCalories(false) }
                true
            } catch (e: Exception) {
                Log.e("Notifications", "Blocked calories channel could not be carried over", e)
                false
            }
        if (migrated) manager.deleteNotificationChannel(OLD_CHANNEL_CALORIES)
        manager.createNotificationChannels(
            listOf(
                NotificationChannel(CHANNEL_REMINDER, "Morgendliche Erinnerung", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Erinnert morgens ans Wiegen, solange für heute noch kein Gewicht eingetragen ist."
                },
                NotificationChannel(CHANNEL_MEALS, "Erinnerung an Gerichte", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Erinnert zu den eingestellten Uhrzeiten daran, die Gerichte einzutragen."
                },
                // MIN: only in the notification shade (at the bottom, often folded to one line), no icon in the
                // status bar and not on the lock screen. No importance hides only the icon.
                NotificationChannel(CHANNEL_CALORIES, "Kalorien heute", NotificationManager.IMPORTANCE_MIN).apply {
                    description = "Zeigt dauerhaft die Kalorien des Tages und wie viel noch zum Ziel bleibt."
                    setShowBadge(false)
                },
            ),
        )
    }

    fun permitted(): Boolean =
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    suspend fun setReminder(enabled: Boolean) {
        settings.setReminder(enabled)
        if (enabled) skipPassedReminder(settings.current().reminderTime)
        applyReminder(settings.current())
    }

    suspend fun setReminderTime(time: LocalTime) {
        settings.setReminderTime(time)
        skipPassedReminder(time)
        applyReminder(settings.current())
    }

    /**
     * A time set to one already passed today starts tomorrow: it is not "missed" and caught up at once. One still to
     * come today does come today (if the weight is still missing then), even after an earlier reminder today.
     */
    private suspend fun skipPassedReminder(time: LocalTime) {
        val now = ZonedDateTime.now()
        if (!now.toLocalTime().isBefore(time)) {
            settings.setReminderHandled(now.toLocalDate())
        } else if (settings.reminderHandled() == now.toLocalDate()) {
            settings.setReminderHandled(now.toLocalDate().minusDays(1))
        }
    }

    suspend fun setCalories(enabled: Boolean) {
        settings.setCalories(enabled)
        applyCalories(settings.current())
    }

    suspend fun setMeals(enabled: Boolean) = mealLock.withLock {
        settings.setMeals(enabled)
        applyMeals(settings.current())
    }

    /** Adds [time] to the meal times, or puts it in place of [replaced]. */
    suspend fun setMealTime(replaced: LocalTime?, time: LocalTime) = mealLock.withLock {
        settings.updateMealTimes { times -> (if (replaced == null) times else times - replaced) + time }
        applyMeals(settings.current())
    }

    suspend fun removeMealTime(time: LocalTime) = mealLock.withLock {
        settings.updateMealTimes { it - time }
        applyMeals(settings.current())
    }

    /** Sets the meal alarm from the settings as they are now, after any edit under way. */
    private suspend fun reapplyMeals() = mealLock.withLock { applyMeals(settings.current()) }

    /** The reminder led into the app to enter a dish: it has done its job. */
    fun dismissMealReminder() = manager.cancel(ID_MEAL)

    /**
     * Sets up alarms, work and the persistent notification again: after a reboot, a time change, an update or when the
     * app starts. A reminder missed meanwhile (phone off, app force-stopped) comes now, if still the same morning.
     * Both run side by side: a receiver has only about 10 s.
     */
    suspend fun restore() = coroutineScope {
        val prefs = settings.current()
        dropStaleReminder()
        applyReminder(prefs)
        if (prefs.reminder && missedReminder(ZonedDateTime.now(), prefs.reminderTime, settings.reminderHandled())) {
            launch { remindIfMissing(LocalDate.now()) }
        }
        reapplyMeals()
        applyCalories(prefs)
    }

    /** One alarm for the next of the meal times; it sets the one after when it goes off. */
    private fun applyMeals(prefs: NotificationPrefs) {
        val next = if (prefs.meals) nextOccurrence(Instant.now(), prefs.mealTimes, ZoneId.systemDefault()) else null
        if (next != null) {
            schedule(Alarm.Meal, next.toInstant())
        } else {
            cancel(Alarm.Meal)
            if (!prefs.meals) manager.cancel(ID_MEAL)
        }
    }

    private fun applyReminder(prefs: NotificationPrefs) {
        if (prefs.reminder) {
            schedule(Alarm.Reminder, nextOccurrence(Instant.now(), prefs.reminderTime, ZoneId.systemDefault()).toInstant())
        } else {
            cancel(Alarm.Reminder)
            manager.cancel(ID_REMINDER)
        }
    }

    private suspend fun applyCalories(prefs: NotificationPrefs) {
        val work = WorkManager.getInstance(context)
        if (prefs.calories) {
            scheduleMidnight()
            // Entries made in the web app show up within the half hour (and at once when the app is opened).
            val request = PeriodicWorkRequestBuilder<CaloriesWorker>(30, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            work.enqueueUniquePeriodicWork(CaloriesWorker.NAME, ExistingPeriodicWorkPolicy.KEEP, request)
            refreshCalories()
        } else {
            cancel(Alarm.Midnight)
            work.cancelUniqueWork(CaloriesWorker.NAME)
            caloriesLock.withLock { cancelCalories() }
        }
    }

    /** What the app wrote: dishes and the goal change the calories, a weight of today makes the reminder moot. */
    suspend fun onChange(change: Change) {
        when (change) {
            Change.Meals -> {
                // A dish was entered: the meal reminder has done its job.
                manager.cancel(ID_MEAL)
                refreshCalories()
            }
            Change.Settings -> refreshCalories()
            Change.Weights -> if (reminderShown()) {
                val date = LocalDate.now()
                val entered = try {
                    container.api.weights(date, date).isNotEmpty()
                } catch (_: ApiException) {
                    false
                }
                // Not the confirmation that took its place meanwhile.
                if (entered && reminderShown()) manager.cancel(ID_REMINDER)
            }
        }
    }

    /** The reminder itself (with its action) rather than its confirmation is shown. */
    private fun reminderShown() = manager.activeNotifications.any { it.id == ID_REMINDER && !it.notification.actions.isNullOrEmpty() }

    /** The connection is gone: nothing of the old server stays. */
    suspend fun onDisconnect() {
        caloriesLock.withLock {
            cancelCalories()
            settings.saveCalories(null)
        }
        manager.cancel(ID_REMINDER)
        manager.cancel(ID_MEAL)
    }

    /**
     * Reads today's calories and shows them, if enabled. Without the server the last value stays; at a new day that
     * is "0 of the goal" (the day starts empty, and anything else would show yesterday as today).
     */
    suspend fun refreshCalories() = caloriesLock.withLock {
        if (!settings.current().calories) return@withLock
        val today = LocalDate.now()
        val fallback = settings.lastCalories()?.let { if (it.date == today) it else it.copy(date = today, total = 0) }
        // A new day shows at once, before the server is asked (whose answer may not come within a receiver's time).
        if (fallback != null && fallback.total == 0) showCalories(fallback)
        val fresh = withTimeoutOrNull(SERVER_TIMEOUT) {
            try {
                if (container.awaitConfig() == null) return@withTimeoutOrNull null
                val day = container.api.day(today)
                CaloriesSnapshot(today, day.totalCalories, day.goal).also { settings.saveCalories(it) }
            } catch (_: ApiException) {
                null
            }
        }
        val snapshot = fresh ?: fallback ?: return@withLock
        // Switched off while the server was asked.
        if (!settings.current().calories) return@withLock
        showCalories(snapshot)
    }

    private fun showCalories(snapshot: CaloriesSnapshot) {
        if (!permitted()) return
        val level = gaugeLevel(snapshot.total, snapshot.goal)
        val notification = Notification.Builder(context, CHANNEL_CALORIES)
            // The gauge stands at the day's calories: where the system shows the small icon (and some put the app
            // icon in its place), and as the large icon beside the text.
            .setSmallIcon(CaloriesGauge.smallIcon(context, level))
            .setLargeIcon(CaloriesGauge.largeIcon(context, level))
            // The level's colour also as the accent, where the system tints the small icon and the header with it.
            .setColor(CaloriesGauge.color(level))
            // The numbers in the title: folded to one line (as MIN notifications usually are), only the title shows.
            .setContentTitle(caloriesText(snapshot.total, snapshot.goal))
            .setContentText("Kalorien heute")
            .setContentIntent(openToday())
            .setOngoing(true)
            // Since Android 14 users may swipe away even ongoing notifications: while enabled, it comes back.
            .setDeleteIntent(broadcast(ACTION_CALORIES_DISMISSED, REQUEST_CALORIES_DISMISSED))
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_STATUS)
            // A group of its own: the system bundles an app's ungrouped notifications, and the reminders would then
            // disappear behind this one. A complete group (summary and one child) is left alone and shows as the child;
            // a summary without children or a child without one counts as ungrouped again since Android 16.
            .setGroup(GROUP_CALORIES)
            .build()
        manager.notify(ID_CALORIES_SUMMARY, caloriesSummary())
        manager.notify(ID_CALORIES, notification)
    }

    /** The summary of the calories' own group: not shown while its one child is there, ongoing like it. */
    private fun caloriesSummary(): Notification = Notification.Builder(context, CHANNEL_CALORIES)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle("Kalorien heute")
        .setContentIntent(openToday())
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setShowWhen(false)
        .setCategory(Notification.CATEGORY_STATUS)
        .setGroup(GROUP_CALORIES)
        .setGroupSummary(true)
        .build()

    private fun cancelCalories() {
        manager.cancel(ID_CALORIES)
        manager.cancel(ID_CALORIES_SUMMARY)
    }

    /** An alarm of [schedule] went off at [target]. */
    suspend fun onAlarm(alarm: Alarm, target: Instant) {
        val prefs = settings.current()
        val after = maxOf(Instant.now(), target)
        when (alarm) {
            Alarm.Reminder -> if (prefs.reminder) {
                schedule(alarm, nextOccurrence(after, prefs.reminderTime, ZoneId.systemDefault()).toInstant())
                remindIfMissing(LocalDate.ofInstant(target, ZoneId.systemDefault()))
            }
            Alarm.Meal -> {
                // Read under the lock: an edit just made is not undone by the times from before it.
                val enabled = mealLock.withLock {
                    val current = settings.current()
                    if (current.meals) nextOccurrence(after, current.mealTimes, ZoneId.systemDefault())?.let { schedule(alarm, it.toInstant()) }
                    current.meals
                }
                // One delivered much later (e.g. held back by the system) would remind of a meal long past: the next
                // one comes in time. Without a server there is nothing to enter.
                if (enabled && Duration.between(target, Instant.now()) < MEAL_REMINDER_LATE && container.awaitConfig() != null) showMealReminder()
            }
            Alarm.Midnight -> if (prefs.calories) {
                scheduleMidnight()
                refreshCalories()
            }
        }
    }

    /**
     * Reminds unless the server knows a weight of [date]; if it cannot be asked, reminds anyway. Once per day: the
     * alarm and the catch-up after a time change may both come for the same reminder.
     */
    private suspend fun remindIfMissing(date: LocalDate) {
        val first = reminderLock.withLock {
            (settings.reminderHandled() != date).also { if (it) settings.setReminderHandled(date) }
        }
        if (!first) return
        if (container.awaitConfig() == null) return
        val entered = withTimeoutOrNull(SERVER_TIMEOUT) {
            try {
                container.api.weights(date, date).isNotEmpty()
            } catch (_: ApiException) {
                false
            }
        } ?: false
        if (!entered) {
            // A new reminder, not a quiet update of one still lying in the shade.
            manager.cancel(ID_REMINDER)
            showReminder(date, error = null)
        }
    }

    /**
     * The answer typed into the reminder of [date]. The reminder ends with its day, but a reply may still come in
     * from a phone that showed it until then: a weight typed today is today's, and an existing one of today is not
     * overwritten by an answer to yesterday's question.
     */
    suspend fun enterWeight(date: LocalDate?, text: CharSequence?) {
        val today = LocalDate.now()
        val kg = when (val input = parseWeightInput(text)) {
            is WeightInput.Invalid -> return showReminder(today, input.message)
            is WeightInput.Valid -> input.kg
        }
        val error = try {
            val saved = withTimeoutOrNull(SERVER_TIMEOUT) {
                if (container.awaitConfig() == null) throw ApiException("Kein Server eingerichtet.")
                if (date != today) {
                    container.api.weights(today, today).firstOrNull()?.let { return@withTimeoutOrNull Saved(it.kg, existed = true) }
                }
                Saved(container.api.setWeight(today, kg).kg, existed = false)
            }
            if (saved != null) return showConfirmation(saved)
            "Der Server antwortet nicht. Bitte erneut versuchen."
        } catch (e: ApiException) {
            // The server's own message, e.g. for a weight it does not accept.
            e.message ?: "Fehler"
        }
        showReminder(today, error)
    }

    private data class Saved(val kg: Int, val existed: Boolean)

    /** A reminder of an earlier day (its timeout runs on elapsed time, so a clock or zone change can outlast it). */
    private fun dropStaleReminder() {
        val today = LocalDate.now().toString()
        manager.activeNotifications.filter { it.id == ID_REMINDER }.forEach {
            val date = it.notification.extras.getString(EXTRA_DATE)
            if (date != null && date != today) manager.cancel(ID_REMINDER)
        }
    }

    /** The reminder of [date]; with an [error] it replaces the shown one quietly (also ending the reply's spinner). */
    private fun showReminder(date: LocalDate, error: String?) {
        if (!permitted()) return manager.cancel(ID_REMINDER)
        val input = RemoteInput.Builder(KEY_WEIGHT).setLabel("Gewicht in kg").build()
        val reply = PendingIntent.getBroadcast(
            context, REQUEST_ENTER_WEIGHT,
            Intent(context, NotificationReceiver::class.java).setAction(ACTION_ENTER_WEIGHT).putExtra(EXTRA_DATE, date.toString()),
            // Mutable: Android puts the typed text into it.
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        val action = Notification.Action.Builder(Icon.createWithResource(context, R.drawable.ic_notification), "Gewicht eintragen", reply)
            .addRemoteInput(input)
            .setAllowGeneratedReplies(false)
            .build()
        val text = error ?: "Dein Gewicht von heute fehlt noch."
        val notification = Notification.Builder(context, CHANNEL_REMINDER)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Schon gewogen?")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openToday())
            .setAutoCancel(true)
            .addAction(action)
            .setOnlyAlertOnce(error != null)
            .addExtras(android.os.Bundle().apply { putString(EXTRA_DATE, date.toString()) })
            // Its question is about this day only.
            .setTimeoutAfter(Duration.between(ZonedDateTime.now(), date.plusDays(1).atStartOfDay(ZoneId.systemDefault())).toMillis().coerceAtLeast(1))
            .build()
        manager.notify(ID_REMINDER, notification)
    }

    /** Takes the reminder's place quietly (which also ends the reply's spinner) and goes away by itself. */
    private fun showConfirmation(saved: Saved) {
        if (!permitted()) return manager.cancel(ID_REMINDER)
        val notification = Notification.Builder(context, CHANNEL_REMINDER)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (saved.existed) "Für heute sind schon ${saved.kg} kg eingetragen" else "${saved.kg} kg eingetragen")
            .setContentIntent(openToday())
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setTimeoutAfter(CONFIRMATION_SHOWN_MS)
            .build()
        manager.notify(ID_REMINDER, notification)
    }

    /** Reminds to enter the dishes; a tap goes straight to entering one. Replaces the previous one. */
    private fun showMealReminder() {
        if (!permitted()) return
        val open = openAddMeal()
        val action = Notification.Action.Builder(Icon.createWithResource(context, R.drawable.ic_notification), "Gericht eintragen", open).build()
        val notification = Notification.Builder(context, CHANNEL_MEALS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Schon gegessen?")
            .setContentText("Denk daran, deine Gerichte einzutragen.")
            .setContentIntent(open)
            .addAction(action)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_REMINDER)
            // About today only.
            .setTimeoutAfter(Duration.between(Instant.now(), nextMidnight(Instant.now(), ZoneId.systemDefault()).toInstant()).toMillis().coerceAtLeast(1))
            .build()
        manager.notify(ID_MEAL, notification)
    }

    private fun openAddMeal(): PendingIntent = PendingIntent.getActivity(
        context, REQUEST_ADD_MEAL,
        Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_ADD_MEAL, true),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun openToday(): PendingIntent = PendingIntent.getActivity(
        context, REQUEST_OPEN_TODAY,
        Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_TODAY, true),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun broadcast(action: String, request: Int, target: Instant? = null): PendingIntent {
        val intent = Intent(context, NotificationReceiver::class.java).setAction(action)
        if (target != null) intent.putExtra(EXTRA_TARGET, target.toEpochMilli())
        return PendingIntent.getBroadcast(context, request, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /**
     * Sets [alarm] to fire at [target], also in Doze; replaces the alarm's previous one. Exact: inexact alarms
     * (WorkManager, `setWindow`, `setAndAllowWhileIdle`) may come an hour late after a night on the nightstand.
     * USE_EXACT_ALARM is granted at install; this app is not distributed through Play, whose policy limits it to
     * alarm clocks and calendars.
     */
    // USE_EXACT_ALARM is granted at install, and canScheduleExactAlarms() guards it; lint only knows SCHEDULE_EXACT_ALARM.
    @SuppressLint("MissingPermission")
    private fun schedule(alarm: Alarm, target: Instant) {
        val intent = broadcast(alarm.action, alarm.request, target)
        if (alarms.canScheduleExactAlarms()) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, target.toEpochMilli(), intent)
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, target.toEpochMilli(), intent)
        }
    }

    /**
     * The day change of the calories: no wake-up of its own (a sleeping screen shows nothing), but exact, so it comes
     * the moment the phone wakes; an inexact one may wait up to an hour, just when the phone is picked up in the
     * morning. refreshCalories puts the new day first, so a slow server still shows it.
     */
    @SuppressLint("MissingPermission")
    private fun scheduleMidnight() {
        val target = nextMidnight(Instant.now(), ZoneId.systemDefault()).toInstant()
        val intent = broadcast(Alarm.Midnight.action, Alarm.Midnight.request, target)
        if (alarms.canScheduleExactAlarms()) {
            alarms.setExact(AlarmManager.RTC, target.toEpochMilli(), intent)
        } else {
            alarms.set(AlarmManager.RTC, target.toEpochMilli(), intent)
        }
    }

    private fun cancel(alarm: Alarm) {
        alarms.cancel(broadcast(alarm.action, alarm.request))
    }

    enum class Alarm(val action: String, val request: Int) {
        Reminder(ACTION_REMINDER_ALARM, 1),
        Midnight(ACTION_MIDNIGHT_ALARM, 2),
        Meal(ACTION_MEAL_ALARM, 3),
    }

    companion object {
        const val CHANNEL_REMINDER = "reminder"
        const val CHANNEL_CALORIES = "calories_quiet"
        private const val OLD_CHANNEL_CALORIES = "calories"
        const val CHANNEL_MEALS = "meals"

        const val ACTION_REMINDER_ALARM = "dev.welles.weighttracker.REMINDER_ALARM"
        const val ACTION_MIDNIGHT_ALARM = "dev.welles.weighttracker.MIDNIGHT_ALARM"
        const val ACTION_MEAL_ALARM = "dev.welles.weighttracker.MEAL_ALARM"
        const val ACTION_ENTER_WEIGHT = "dev.welles.weighttracker.ENTER_WEIGHT"
        const val ACTION_CALORIES_DISMISSED = "dev.welles.weighttracker.CALORIES_DISMISSED"
        const val EXTRA_TARGET = "target"
        const val EXTRA_DATE = "date"
        const val KEY_WEIGHT = "weight"

        private const val ID_REMINDER = 1
        private const val ID_CALORIES = 2
        private const val ID_MEAL = 3
        private const val ID_CALORIES_SUMMARY = 4

        private const val GROUP_CALORIES = "calories"

        private const val REQUEST_OPEN_TODAY = 10
        private const val REQUEST_ENTER_WEIGHT = 11
        private const val REQUEST_CALORIES_DISMISSED = 12
        private const val REQUEST_ADD_MEAL = 13

        private const val CONFIRMATION_SHOWN_MS = 10_000L

        /** A meal reminder delivered later than this is left out. */
        private val MEAL_REMINDER_LATE: Duration = Duration.ofHours(1)

        /** A receiver has about 10 s; what the server has not answered by then counts as unreachable. */
        private val SERVER_TIMEOUT = 8.seconds
    }
}
