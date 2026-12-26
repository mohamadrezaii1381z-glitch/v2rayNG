package com.v2ray.ang.ui.hardvpn.data.openvpn

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkerParameters
import androidx.work.multiprocess.RemoteWorkManager
import com.v2ray.ang.AppConfig
import com.v2ray.ang.ui.hardvpn.data.UpdateRoute
import com.v2ray.ang.util.LogUtil
import java.util.concurrent.TimeUnit

/** Keeps the OpenVPN lists at most about a day old, also when the app is never opened. */
class OpenVpnUpdateWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val repository = OpenVpnRepository(applicationContext)
        val report = repository.refresh(UpdateRoute.current(applicationContext, vpnConnected = false), dueOnly = true)
        LogUtil.i(
            AppConfig.TAG,
            "OpenVPN daily refresh: updated=${report.updatedSources} failed=${report.failedSources}"
        )
        return if (repository.hasOverdueList() && runAttemptCount < MAX_RETRIES) Result.retry() else Result.success()
    }

    companion object {
        private const val WORK_NAME = "hardvpn_openvpn_daily_update"
        private const val MAX_RETRIES = 3

        /** More often than daily, so one missed run does not cost a day. Fresh lists are skipped. */
        private const val CHECK_HOURS = 6L

        /** Idempotent: an existing schedule keeps its timing, so calling this on every launch is safe. */
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<OpenVpnUpdateWorker>(CHECK_HOURS, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                .build()
            RemoteWorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                // Not KEEP: earlier versions scheduled one check a day.
                ExistingPeriodicWorkPolicy.UPDATE,
                request,
            )
        }
    }
}
