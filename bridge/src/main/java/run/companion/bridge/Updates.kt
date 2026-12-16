package run.companion.bridge

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal object Updates {
    const val JOB = 18001
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    fun prefs(c: Context) = c.getSharedPreferences("bridge", Context.MODE_PRIVATE)
    fun status(c: Context, message: String) { prefs(c).edit().putString("status", message).apply() }

    fun schedule(c: Context, enabled: Boolean) {
        val scheduler = c.getSystemService(JobScheduler::class.java)
        if (enabled) {
            val job = JobInfo.Builder(JOB, ComponentName(c, UpdateJob::class.java))
                .setRequiresCharging(true).setRequiresDeviceIdle(true)
                .setPeriodic(15 * 60 * 1000L).setPersisted(true).build()
            if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) {
                status(c, "Android could not schedule background checks. Try enabling them again.")
                return
            }
        } else scheduler.cancel(JOB)
        prefs(c).edit().putBoolean("auto", enabled).apply()
    }

    fun check(c: Context, eligible: () -> Boolean = { true }, done: () -> Unit = {}) {
        val app = c.applicationContext
        executor.execute {
            try {
                if (!eligible()) return@execute
                val tree = prefs(app).getString("folder", null) ?: return@execute
                if (!app.packageManager.canRequestPackageInstalls()) {
                    status(app, "Allow installs from Stride Bridge in Android settings.")
                    return@execute
                }
                if (BridgeInstaller.hasActiveSession(app)) return@execute
                val previousResult = prefs(app).getLong("resultCount", 0)
                val message = BridgeInstaller.scanAndInstall(app, Uri.parse(tree)) {
                    eligible() && prefs(app).getString("folder", null) == tree
                }
                // A result callback can race with commit returning. Keep its more specific status.
                main.post {
                    if (prefs(app).getInt("review", -1) == -1 &&
                        prefs(app).getLong("resultCount", 0) == previousResult) status(app, message)
                }
            } catch (e: Exception) {
                status(app, e.localizedMessage ?: "Update check failed. Try again.")
            } finally {
                main.post(done)
            }
        }
    }
}

class UpdateJob : JobService() {
    private var active: AtomicBoolean? = null
    override fun onStartJob(params: JobParameters): Boolean {
        val token = AtomicBoolean(true)
        active = token
        Updates.check(this, { token.get() && Updates.prefs(this).getBoolean("auto", false) }) {
            if (token.getAndSet(false)) jobFinished(params, false)
        }
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean {
        active?.set(false)
        return false
    }
}
