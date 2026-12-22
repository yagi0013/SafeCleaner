package jp.yagi.safecleaner.accessibility

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import jp.yagi.safecleaner.util.AppLog

/** Re-check the accessibility service after boot or an app update. */
class AccessibilityRepairReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        AppLog.i("accessibility=repair_check trigger=${intent.action}")
        AccessibilityStatus.repairIfPermitted(context)
    }
}
