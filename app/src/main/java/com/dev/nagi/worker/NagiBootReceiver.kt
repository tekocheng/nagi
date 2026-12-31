package com.dev.nagi.worker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.dev.nagi.data.hyperos.HyperOsSuiteEngine
import com.dev.nagi.data.shell.ShellRunner
import java.util.concurrent.TimeUnit

class NagiBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val appCtx = context.applicationContext
        val wantsKernel = HyperOsSuiteEngine.isKernelCoolDownBootEnabled(appCtx)
        val wantsTelemetry = HyperOsSuiteEngine.isTelemetryCoolDownBootEnabled(appCtx)
        if (!wantsKernel && !wantsTelemetry) return

        val req = OneTimeWorkRequestBuilder<NagiCoolDownBootWorker>()
            .setInitialDelay(25L, TimeUnit.SECONDS)
            .build()
        runCatching {
            WorkManager.getInstance(appCtx).enqueueUniqueWork(
                "nagi_cooldown_boot",
                ExistingWorkPolicy.KEEP,
                req,
            )
        }
    }
}

class NagiCoolDownBootWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val wantsKernel = HyperOsSuiteEngine.isKernelCoolDownBootEnabled(applicationContext)
        val wantsTelemetry = HyperOsSuiteEngine.isTelemetryCoolDownBootEnabled(applicationContext)
        if (!wantsKernel && !wantsTelemetry) return Result.success()

        if (!ShellRunner.hasRootNow(forceProbe = true)) {
            return if (runAttemptCount < 2) Result.retry() else Result.success()
        }
        var shouldRetry = false
        if (wantsTelemetry) {
            val (logOk, _) = HyperOsSuiteEngine.setHyperOsLogcatSilenced(true)
            val (telOk, _) = HyperOsSuiteEngine.setHyperOsTelemetryFrozen(applicationContext, true)
            if (!logOk || !telOk) shouldRetry = true
        }
        if (wantsKernel) {
            val (kOk, _) = HyperOsSuiteEngine.setHyperOsKernelCoolDown(applicationContext, true)
            if (!kOk) shouldRetry = true
        }
        return if (shouldRetry && runAttemptCount < 2) Result.retry() else Result.success()
    }
}
