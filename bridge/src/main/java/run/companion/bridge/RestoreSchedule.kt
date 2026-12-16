package run.companion.bridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class RestoreSchedule : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED && Updates.prefs(context).getBoolean("auto", false)) {
            Updates.schedule(context, true)
        }
    }
}
