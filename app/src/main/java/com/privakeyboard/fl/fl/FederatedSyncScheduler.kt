package com.privakeyboard.fl.fl

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.privakeyboard.fl.data.AppSettings
import java.util.concurrent.TimeUnit

object FederatedSyncScheduler {
    const val PERIODIC_WORK_NAME = "federated_periodic_sync"
    const val IMMEDIATE_WORK_NAME = "federated_sync_now"
    const val MIN_PERIODIC_MINUTES = 15

    fun schedule(context: Context, settings: AppSettings) {
        val manager = WorkManager.getInstance(context.applicationContext)

        if (!settings.federatedEnabled || !settings.autoPeriodicSync) {
            manager.cancelUniqueWork(PERIODIC_WORK_NAME)
            return
        }

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(
                if (settings.chargingWifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED,
            )
            .setRequiresCharging(settings.chargingWifiOnly)
            .build()

        val periodic = PeriodicWorkRequestBuilder<FederatedSyncWorker>(
            settings.syncIntervalMinutes.toLong().coerceAtLeast(MIN_PERIODIC_MINUTES.toLong()),
            TimeUnit.MINUTES,
        )
            .setConstraints(constraints)
            .build()

        manager.enqueueUniquePeriodicWork(
            PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            periodic,
        )
    }

    fun triggerNow(context: Context) {
        val oneShot = OneTimeWorkRequestBuilder<FederatedSyncWorker>().build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            IMMEDIATE_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            oneShot,
        )
    }

    fun triggerNow(context: Context, settings: AppSettings) {
        if (!settings.federatedEnabled) {
            return
        }

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(
                if (settings.chargingWifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED,
            )
            .setRequiresCharging(settings.chargingWifiOnly)
            .build()

        val oneShot = OneTimeWorkRequestBuilder<FederatedSyncWorker>()
            .setConstraints(constraints)
            .build()

        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            IMMEDIATE_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            oneShot,
        )
    }
}
