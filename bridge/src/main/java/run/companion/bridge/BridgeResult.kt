package run.companion.bridge

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle

private const val CHANNEL = "install_review"
private const val SYSTEM_REVIEW = "system_review"
private var liveReview: Pair<Int, Intent>? = null

private fun reviewIntent(c: Context) = Intent(c, ReviewUpdate::class.java)

internal fun reviewUpdate(c: Context) {
    val id = Updates.prefs(c).getInt("review", -1)
    if (id < 0) return
    liveReview?.takeIf { it.first == id }?.let {
        c.startActivity(it.second)
        return
    }
    val action = PendingIntent.getActivity(c, id, reviewIntent(c),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE)
    if (action != null) {
        try { action.send(); return } catch (_: PendingIntent.CanceledException) {}
    }
    // Android discarded the confirmation action. Recreate it using a fresh install session.
    val installer = c.packageManager.packageInstaller
    if (installer.mySessions.any { it.sessionId == id }) installer.abandonSession(id)
    Updates.prefs(c).edit().remove("review").apply()
    Updates.check(c)
}

class BridgeResult : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        val id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        if (id < 0) return
        val label = when (intent.getStringExtra("bridge_package")) {
            "run.companion.research" -> "Stride R&D"
            "run.companion.bridge" -> "Stride Bridge"
            else -> return
        }
        val prefs = Updates.prefs(c)
        val edit = prefs.edit().putLong("resultCount", prefs.getLong("resultCount", 0) + 1)
        val manager = c.getSystemService(NotificationManager::class.java)
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirmation = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                liveReview = id to confirmation
                val review = reviewIntent(c).putExtra(SYSTEM_REVIEW, confirmation)
                val tap = PendingIntent.getActivity(c, id, review,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                edit.putInt("review", id).putString("status", "Android needs your approval to install $label.").apply()
                if (Build.VERSION.SDK_INT >= 33 &&
                    c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
                manager.createNotificationChannel(NotificationChannel(CHANNEL, "Update approvals",
                    NotificationManager.IMPORTANCE_DEFAULT))
                manager.notify(id, Notification.Builder(c, CHANNEL)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle("Review $label update").setContentText("Tap to open the Android installer.")
                    .setContentIntent(tap).build())
            }
            else -> {
                if (liveReview?.first == id) liveReview = null
                manager.cancel(id)
                if (prefs.getInt("review", -1) == id) edit.remove("review")
                val message = when (status) {
                    PackageInstaller.STATUS_SUCCESS -> "$label installed."
                    PackageInstaller.STATUS_FAILURE_TIMEOUT -> {
                        runCatching { c.packageManager.packageInstaller.abandonSession(id) }
                        "Android deferred the $label update. The bridge will check again."
                    }
                    PackageInstaller.STATUS_FAILURE_ABORTED -> "$label update canceled."
                    else -> "$label update failed. ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()}"
                }
                edit.putString("status", message).apply()
            }
        }
    }
}

class ReviewUpdate : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        val confirmation = intent.getParcelableExtra<Intent>(SYSTEM_REVIEW)
        if (savedInstanceState == null && confirmation != null) startActivity(confirmation)
        finish()
    }
}
