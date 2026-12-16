package run.companion.bridge

import android.app.job.JobScheduler
import android.content.Context
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UpdateScheduleTest {
    @Test fun automaticChecksAreOptInAndCanBeStopped() {
        val context: Context = RuntimeEnvironment.getApplication()
        val scheduler = context.getSystemService(JobScheduler::class.java)
        assertNull(scheduler.getPendingJob(Updates.JOB))
        assertFalse(Updates.prefs(context).getBoolean("auto", false))

        Updates.schedule(context, true)
        val job = requireNotNull(scheduler.getPendingJob(Updates.JOB))
        assertTrue(job.isPeriodic)
        assertTrue(job.isPersisted)
        assertTrue(job.isRequireCharging)
        assertTrue(job.isRequireDeviceIdle)
        assertEquals(UpdateJob::class.java.name, job.service.className)
        assertTrue(Updates.prefs(context).getBoolean("auto", false))

        Updates.schedule(context, false)
        assertNull(scheduler.getPendingJob(Updates.JOB))
        assertFalse(Updates.prefs(context).getBoolean("auto", true))
    }
}
