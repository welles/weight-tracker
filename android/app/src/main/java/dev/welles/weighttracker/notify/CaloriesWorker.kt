package dev.welles.weighttracker.notify

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dev.welles.weighttracker.WeightTrackerApp

/** Refreshes the "calories today" notification now and then, so that entries of the web app show up too. */
class CaloriesWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        (applicationContext as WeightTrackerApp).container.notifications.refreshCalories()
        return Result.success()
    }

    companion object {
        /** WorkManager keeps the work under this name and the class name: keep both. */
        const val NAME = "calories"
    }
}
