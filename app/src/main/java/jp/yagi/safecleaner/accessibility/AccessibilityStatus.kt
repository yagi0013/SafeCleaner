package jp.yagi.safecleaner.accessibility

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import jp.yagi.safecleaner.util.AppLog

object AccessibilityStatus {
    fun isEnabled(context: Context): Boolean {
        val expected = ComponentName(context, CleanerAccessibilityService::class.java)
        val manager = context.getSystemService(AccessibilityManager::class.java)
        return manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { ComponentName.unflattenFromString(it.id) == expected }
    }

    /** OEM firmware can retain the enabled setting after killing the bound service. */
    fun isOperational(context: Context): Boolean =
        isEnabled(context) && CleanerAccessibilityService.connectedService.value != null

    /**
     * Restore this app's accessibility service if OEM firmware dropped it.
     *
     * This only does anything when WRITE_SECURE_SETTINGS was explicitly granted via adb
     * (`adb shell pm grant jp.yagi.safecleaner android.permission.WRITE_SECURE_SETTINGS`),
     * which is the user's opt-in. Other enabled services are preserved untouched.
     *
     * @return true when the service was already enabled, or the restore write succeeded.
     * Binding completes asynchronously; see [isOperational].
     */
    fun repairIfPermitted(context: Context): Boolean {
        if (isEnabled(context)) return true
        if (context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        val expected = ComponentName(context, CleanerAccessibilityService::class.java)
        val resolver = context.contentResolver
        val current = Settings.Secure.getString(
            resolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ).orEmpty()
        val entries = current.split(':').filter { it.isNotBlank() }
        if (entries.any { ComponentName.unflattenFromString(it) == expected }) {
            // Listed but not bound: rewriting the same value can nudge the system to rebind.
            AppLog.w("accessibility=repair listed_but_unbound rewriting_setting")
        }
        val updated = (entries.filter {
            ComponentName.unflattenFromString(it) != expected
        } + expected.flattenToString()).joinToString(":")
        val wroteServices = runCatching {
            Settings.Secure.putString(
                resolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                updated,
            )
        }.getOrDefault(false)
        val wroteEnabled = runCatching {
            Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
        }.getOrDefault(false)
        // The system binds the service asynchronously (under a second on the test OPPO),
        // and the bind callback runs on the main thread, so callers must not block here.
        AppLog.i(
            "accessibility=repair wrote_services=$wroteServices wrote_enabled=$wroteEnabled",
        )
        return wroteServices && wroteEnabled
    }
}
