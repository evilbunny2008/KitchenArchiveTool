/*
 * SyncScheduler.kt
 *
 * Copyright 2026 by MicMun
 */
package com.odiousapps.kat.services.sync

import android.content.Context
import androidx.annotation.WorkerThread
import androidx.lifecycle.LiveData
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.odiousapps.kat.nextcloudapi.Accounts
import com.odiousapps.kat.settings.PreferenceData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/**
 * Schedules and triggers recipe sync via WorkManager.
 *
 * This replaces the previous approach (a foreground Service armed by a
 * raw AlarmManager repeating alarm, re-armed on every boot via a
 * BOOT_COMPLETED receiver). That approach is what crashed: calling
 * startForeground() requires the base android.permission.FOREGROUND_SERVICE
 * permission in addition to the type-specific one (FOREGROUND_SERVICE_DATA_SYNC),
 * and a recipe sync -- a quick background check-and-download the person
 * isn't necessarily watching happen -- doesn't really fit what foreground
 * services are meant for (an ongoing task the person is actively aware
 * of, like music playback). WorkManager is the platform-recommended
 * replacement for exactly this kind of periodic background sync:
 * - No foreground-service permission or persistent notification needed.
 * - Automatically respects Doze/battery-optimization windows.
 * - The wifi-only setting becomes a real NetworkType constraint instead
 *   of a manual runtime check.
 * - Periodic work survives reboots on its own -- no BOOT_COMPLETED
 *   receiver needed to re-arm anything (unlike the previous AlarmManager
 *   approach, which is why BootReceiver was removed rather than updated).
 *
 * There was also a latent bug in the previous scheduling path worth
 * noting: the AlarmManager's PendingIntent targeted LocalBroadcastReceiver
 * as a manifest-registered (not LocalBroadcastManager-registered)
 * receiver, so Android instantiated a fresh instance with no
 * RecipeListFragment reference on every alarm firing -- meaning the
 * scheduled background sync's "start" broadcast was calling
 * `mRecipeFragment?.onRefresh()` on a value that was always null. Background
 * sync was silently a no-op before this migration, regardless of today's
 * permission crash.
 *
 * SyncWorker does show a progress notification for periodic (background)
 * syncs -- see SyncWorker/SyncNotificationHelper -- but that's a plain,
 * dismissible notification posted directly via NotificationManagerCompat,
 * not a call to setForeground()/startForeground(). The two look similar
 * but aren't: setForeground() is what actually requires the
 * FOREGROUND_SERVICE permission this class deliberately avoids, since it
 * promotes the whole Worker to a foreground-service-backed task (with an
 * un-dismissable notification) specifically to protect it from being
 * killed under Doze/background limits -- protection a quick
 * check-and-download doesn't need. A plain notification just displays
 * progress; it doesn't change how the work itself is scheduled or
 * protected, and only needs the already-declared POST_NOTIFICATIONS
 * permission.
 *
 * @author MicMun
 * @version 1.0, 04.09.26
 */
object SyncScheduler {
   // Single-threaded so back-to-back reschedules (e.g. interval then
   // wifi-only changed together) apply in the order they were requested.
   private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

   private const val PERIODIC_WORK_NAME = "recipe_sync_periodic"
   private const val MANUAL_WORK_NAME = "recipe_sync_manual"

   const val SYNC_SERVICE_INTERVAL_DEFAULT = 24
   const val SYNC_SERVICE_WIFI_ONLY_DEFAULT = true

   /**
    * (Re)applies the periodic schedule from current preferences. Safe to
    * call any time settings that affect it change (interval, wifi-only)
    * or on app startup: ExistingPeriodicWorkPolicy.UPDATE means this is
    * effectively a no-op if nothing actually changed, and cleanly
    * replaces the schedule (new interval/constraints take effect from
    * the next run) if something did -- no manual cancel-then-reschedule
    * dance required, unlike the old AlarmManager approach.
    */
   fun reschedule(context: Context) {
      val appContext = context.applicationContext
      // Runs off the calling thread: Accounts.getCurrentAccount() does
      // blocking AccountManager IPC (@WorkerThread), and callers include
      // MainActivity.onCreate and preference setters on the main thread.
      scope.launch { applySchedule(appContext) }
   }

   @WorkerThread
   private suspend fun applySchedule(appContext: Context) {
      val workManager = WorkManager.getInstance(appContext)

      if (Accounts(appContext).getCurrentAccount() == null || !PreferenceData.getInstance().isSyncServiceEnabled()) {
         workManager.cancelUniqueWork(PERIODIC_WORK_NAME)
         return
      }

      val intervalHours = PreferenceData.getInstance().getSyncServiceInterval().toLong()
      val constraints = Constraints.Builder()
         .setRequiredNetworkType(
            if (PreferenceData.getInstance().isWifiOnly()) NetworkType.UNMETERED else NetworkType.CONNECTED
         )
         .build()

      // WorkManager enforces a 15-minute minimum periodic interval --
      // comfortably under every value PreferenceData's interval setting
      // actually offers (hours), so no clamping needed here.
      val request = PeriodicWorkRequestBuilder<SyncWorker>(intervalHours, TimeUnit.HOURS)
         .setConstraints(constraints)
         .setInputData(workDataOf(SyncWorker.KEY_IS_MANUAL_SYNC to false))
         .build()

      workManager.enqueueUniquePeriodicWork(PERIODIC_WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
   }

   /** Cancels scheduled and running syncs, e.g. before logging out of an account. */
   fun cancelAll(context: Context) {
      val workManager = WorkManager.getInstance(context.applicationContext)
      workManager.cancelUniqueWork(PERIODIC_WORK_NAME)
      workManager.cancelUniqueWork(MANUAL_WORK_NAME)
   }

   /**
    * Triggers an immediate one-off sync (pull-to-refresh, or the initial
    * sync right after logging in). Deduplicated by unique work name with
    * the KEEP policy, so a rapid double pull-to-refresh doesn't queue a
    * second sync on top of one already running.
    */
   fun syncNow(context: Context) {
      val request = OneTimeWorkRequestBuilder<SyncWorker>()
         .setInputData(workDataOf(SyncWorker.KEY_IS_MANUAL_SYNC to true))
         .build()
      WorkManager.getInstance(context.applicationContext)
         .enqueueUniqueWork(MANUAL_WORK_NAME, ExistingWorkPolicy.KEEP, request)
   }

   /**
    * Observes the state of syncNow()'s work, keyed by the same unique
    * work name. Unlike a one-shot broadcast (see SyncWorker's own
    * SYNC_UPDATE_BROADCAST, used elsewhere for the pull-to-refresh
    * spinner), a fresh observer here immediately sees whatever the
    * CURRENT state actually is -- including "already finished" --
    * rather than only future transitions. That matters for a caller
    * that might start (or restart) observing partway through, e.g.
    * LoginActivity re-observing after a configuration change recreates
    * it while the initial post-login sync is still running: a plain
    * broadcast fired once, earlier, by the previous Activity instance
    * would simply be missed.
    */
   fun observeManualSyncState(context: Context): LiveData<List<WorkInfo>> {
      return WorkManager.getInstance(context.applicationContext)
         .getWorkInfosForUniqueWorkLiveData(MANUAL_WORK_NAME)
   }
}
