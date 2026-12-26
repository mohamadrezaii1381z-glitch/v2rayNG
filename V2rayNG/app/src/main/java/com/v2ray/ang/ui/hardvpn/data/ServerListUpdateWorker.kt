package com.v2ray.ang.ui.hardvpn.data

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkerParameters
import androidx.work.multiprocess.RemoteWorkManager
import com.v2ray.ang.AngApplication
import com.v2ray.ang.AppConfig
import com.v2ray.ang.util.LogUtil
import java.util.concurrent.TimeUnit

/**
 * Keeps the Home and ExploreVPN lists at most about a day old, also when the app is never opened.
 *
 * Separate from v2rayNG's SubscriptionUpdater, which knows one address per list and counts a failed
 * download as the update of that day. This one tries every backup address and repeats a failure.
 */
class ServerListUpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val repository = HardVpnRepository(applicationContext as AngApplication)
        val changed = repository.syncSources(UpdateRoute.current(applicationContext, vpnConnected = false))
        val overdue = repository.hasOverdueSource()
        LogUtil.i(AppConfig.TAG, "HardVPN daily lists: changed=$changed overdue=$overdue")
        return if (overdue && runAttemptCount < MAX_RETRIES) Result.retry() else Result.success()
    }

    companion object {
        private const val WORK_NAME = "hardvpn_server_lists_update"
        private const val MAX_RETRIES = 3

        /** More often than daily, so one missed run does not cost a day. Fresh lists are skipped. */
        private const val CHECK_HOURS = 6L

        /** Idempotent: an existing schedule is kept. */
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<ServerListUpdateWorker>(CHECK_HOURS, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                .setInitialDelay(CHECK_HOURS, TimeUnit.HOURS)
                .build()
            RemoteWorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }
    }
}
