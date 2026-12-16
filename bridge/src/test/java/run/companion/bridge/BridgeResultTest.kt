package run.companion.bridge

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BridgeResultTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private fun result(id: Int, status: Int) = Intent()
        .putExtra("bridge_package", "run.companion.research")
        .putExtra(PackageInstaller.EXTRA_SESSION_ID, id)
        .putExtra(PackageInstaller.EXTRA_STATUS, status)

    @Test fun approvalRemainsAvailableInTheBridgeUntilInstallCompletes() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val receiver = BridgeResult()
        val prefs = Updates.prefs(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        val pending = result(21, PackageInstaller.STATUS_PENDING_USER_ACTION)
            .putExtra(Intent.EXTRA_INTENT, Intent("android.intent.action.CONFIRM_INSTALL"))
        receiver.onReceive(context, pending)
        assertEquals(21, prefs.getInt("review", -1))
        assertTrue(manager.activeNotifications.any { it.id == 21 })
        receiver.onReceive(context, result(21, PackageInstaller.STATUS_SUCCESS))
        assertFalse(prefs.contains("review"))
        assertTrue(manager.activeNotifications.none { it.id == 21 })
        assertEquals("Stride R&D installed.", prefs.getString("status", null))
    }

    @Test fun missingNotificationPermissionLeavesApprovalAvailableInApp() {
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        BridgeResult().onReceive(context, result(22, PackageInstaller.STATUS_PENDING_USER_ACTION)
            .putExtra(Intent.EXTRA_INTENT, Intent("android.intent.action.CONFIRM_INSTALL")))
        assertEquals(22, Updates.prefs(context).getInt("review", -1))
        assertTrue(context.getSystemService(NotificationManager::class.java).activeNotifications.isEmpty())
    }

    @Test fun unrelatedCallbackCannotClearCurrentApproval() {
        val prefs = Updates.prefs(context)
        prefs.edit().putInt("review", 21).apply()
        val unrelated = result(21, PackageInstaller.STATUS_SUCCESS)
            .putExtra("bridge_package", "another.app")
        BridgeResult().onReceive(context, unrelated)
        assertEquals(21, prefs.getInt("review", -1))
        assertFalse(prefs.contains("status"))
    }
}
