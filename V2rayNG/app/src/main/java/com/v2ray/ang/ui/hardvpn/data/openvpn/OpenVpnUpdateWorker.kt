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
import com.v2ray.ang.util.LogUtil
import java.util.concurrent.TimeUnit

/** Refreshes the OpenVPN lists once a day while the device is online. */
class OpenVpnUpdateWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val report = OpenVpnRepository(applicationContext).refresh()
        LogUtil.i(
            AppConfig.TAG,
            "OpenVPN daily refresh: updated=${report.updatedSources} failed=${report.failedSources}"
        )
        val nothingUpdated = report.failedSources > 0 && report.updatedSources == 0
        return if (nothingUpdated && runAttemptCount < MAX_RETRIES) Result.retry() else Result.success()
    }

    companion object {
        private const val WORK_NAME = "hardvpn_openvpn_daily_update"
        private const val MAX_RETRIES = 3

        /** Idempotent: an existing schedule is kept, so calling this on every launch is safe. */
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<OpenVpnUpdateWorker>(1, TimeUnit.DAYS)
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                .build()
            RemoteWorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }
    }
}
