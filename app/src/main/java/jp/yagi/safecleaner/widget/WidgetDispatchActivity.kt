package jp.yagi.safecleaner.widget

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import jp.yagi.safecleaner.MainActivity
import jp.yagi.safecleaner.SafeCleanerApp
import jp.yagi.safecleaner.accessibility.AccessibilityStatus
import jp.yagi.safecleaner.model.CleanerMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class WidgetDispatchActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mode = intent.getStringExtra(EXTRA_MODE)?.let {
            runCatching { CleanerMode.valueOf(it) }.getOrNull()
        } ?: CleanerMode.CLEAN_ALL

        if (AccessibilityStatus.isOperational(this)) {
            dispatch(mode)
            return
        }
        if (!AccessibilityStatus.repairIfPermitted(this)) {
            openMainWithWarning()
            return
        }
        // Restore was written; wait asynchronously for the system to bind the service.
        lifecycleScope.launch {
            val deadline = System.currentTimeMillis() + 3_000
            while (!AccessibilityStatus.isOperational(this@WidgetDispatchActivity) &&
                System.currentTimeMillis() < deadline
            ) {
                delay(50)
            }
            if (AccessibilityStatus.isOperational(this@WidgetDispatchActivity)) {
                dispatch(mode)
            } else {
                openMainWithWarning()
            }
        }
    }

    private fun dispatch(mode: CleanerMode) {
        val app = application as SafeCleanerApp
        if (!app.cleanerController.start(mode)) {
            Toast.makeText(this, "現在クリーン処理中です", Toast.LENGTH_SHORT).show()
        }
        finish()
    }

    private fun openMainWithWarning() {
        startActivity(
            Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_ACCESSIBILITY_REQUIRED, true),
        )
        Toast.makeText(this, "ユーザー補助サービスを有効にしてください", Toast.LENGTH_LONG).show()
        finish()
    }

    companion object { const val EXTRA_MODE = "cleaner_mode" }
}
