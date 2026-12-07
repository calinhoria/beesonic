package com.beesonic.client.data

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import com.beesonic.client.BeeSonicApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Keeps the catalog fresh when the app is closed, subject to Android's scheduling constraints. */
class CatalogRefreshJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var refresh: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val app = application as BeeSonicApp
        if (!app.prefs.loggedIn || app.prefs.offlineBudget >= 0) return false
        refresh = scope.launch {
            val retry = try {
                app.api.refreshCatalog(maxAgeMillis = 30 * 60 * 1_000L)
                false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("BeeSonic", "Scheduled catalog sync failed (${e.javaClass.simpleName})")
                true
            }
            jobFinished(params, retry)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        refresh?.cancel()
        return (application as BeeSonicApp).prefs.offlineBudget < 0
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val JOB_ID = 4182
        internal const val DAY_MS = 24 * 60 * 60 * 1_000L

        fun schedule(context: Context, enabled: Boolean) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (!enabled) scheduler.cancel(JOB_ID)
            else if (scheduler.getPendingJob(JOB_ID) == null) {
                scheduler.schedule(
                    JobInfo.Builder(JOB_ID, ComponentName(context, CatalogRefreshJob::class.java))
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                        .setPeriodic(DAY_MS)
                        .setPersisted(true)
                        .build()
                )
            }
        }
    }
}
