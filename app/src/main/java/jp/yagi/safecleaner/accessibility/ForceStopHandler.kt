package jp.yagi.safecleaner.accessibility

import android.view.accessibility.AccessibilityNodeInfo
import jp.yagi.safecleaner.model.StepStatus
import jp.yagi.safecleaner.util.AppLog

data class StepResult(val status: StepStatus, val reason: String? = null)

class ForceStopHandler(
    private val service: CleanerAccessibilityService,
    private val navigator: SettingsNavigator,
    private val resolver: OemUiResolver,
) {
    private sealed interface PostClickState {
        data object Confirmation : PostClickState
        data object Completed : PostClickState
    }

    suspend fun execute(packageName: String, onConfirming: () -> Unit): StepResult {
        val alreadyStopped = navigator.isPackageStopped(packageName)
        AppLog.i("package=$packageName operation=force_stop stage=precheck stopped=$alreadyStopped")
        if (alreadyStopped) return skipped(packageName, "強制停止：停止済みを確認しました", "precheck")
        val diagnostics = ButtonDiagnostics(packageName, "force_stop")
        val candidateStartedAt = android.os.SystemClock.uptimeMillis()
        val candidate = service.awaitRoot(5_000) { root ->
            val snapshot = navigator.scanAppInfo(root)
            diagnostics.enabledCandidate(snapshot.matchesTarget, snapshot.forceStop)
        } ?: return skipped(
            packageName, buttonUnavailableReason("強制停止", diagnostics.state),
        )
        val button = NodeFinder.clickable(candidate) ?: return skipped(packageName, "強制停止：検出後、クリック可能なノードを確認できません")
        if (!button.isEnabled) return skipped(packageName, "強制停止：検出後、ボタンが無効になりました")

        AppLog.i("package=$packageName operation=force_stop stage=button_ready elapsed_ms=${android.os.SystemClock.uptimeMillis() - candidateStartedAt} id=${candidate.viewIdResourceName} text=${candidate.text}")
        val clickEventVersion = service.settingsEventVersion
        // The candidate was verified against the target page in the scan that just returned,
        // so click it now instead of paying for another full hierarchy scan first. Only if
        // that click is refused do we re-resolve, in case Settings replaced the node.
        val clicked = button.performAction(AccessibilityNodeInfo.ACTION_CLICK) ||
            service.awaitRoot(2_000) { root ->
                val freshButton = navigator.scanAppInfo(root).forceStop?.let(NodeFinder::clickable)
                    ?.takeIf { it.isEnabled } ?: return@awaitRoot null
                true.takeIf { freshButton.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
            } == true
        AppLog.i("package=$packageName operation=force_stop stage=click accepted=$clicked")
        if (!clicked) {
            return recordStep(packageName, "force_stop", "click", StepResult(StepStatus.FAILED, "強制停止：クリック受付を確認できません"))
        }
        onConfirming()

        // Observe the confirmation dialog and direct-stop OEM behavior in one loop. A disabled
        // button is accepted only on the exact target page after a fresh post-click event.
        val postClickState = service.awaitRoot(5_000) { root ->
            when {
                findSafeConfirmation(root) != null -> PostClickState.Confirmation
                isCompletionVerified(packageName, root, clickEventVersion) -> PostClickState.Completed
                else -> null
            }
        }

        AppLog.i("package=$packageName operation=force_stop stage=post_click state=${postClickState ?: "TIMEOUT"}")
        when (postClickState) {
            PostClickState.Confirmation -> {
                // Re-resolve on every attempt because OEM Settings often replaces dialog nodes
                // between the accessibility event and the click.
                val confirmed = service.awaitRoot(3_000) { root ->
                    val confirmButton = findSafeConfirmation(root)?.let(NodeFinder::clickable)
                        ?.takeIf { it.isEnabled } ?: return@awaitRoot null
                    true.takeIf { confirmButton.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
                } == true
                AppLog.i("package=$packageName operation=force_stop stage=confirmation accepted=$confirmed")
                if (!confirmed) {
                    return recordStep(packageName, "force_stop", "confirmation", StepResult(StepStatus.FAILED, "強制停止：確認ダイアログのクリック受付を確認できません"))
                }
            }
            PostClickState.Completed -> Unit
            null -> {
                return recordStep(packageName, "force_stop", "post_click", StepResult(StepStatus.FAILED, "強制停止：確認ダイアログも停止完了も確認できません"))
            }
        }

        val completed = postClickState == PostClickState.Completed || service.awaitRoot(5_000) { root ->
            Unit.takeIf { isCompletionVerified(packageName, root, clickEventVersion) }
        } != null
        AppLog.i("package=$packageName operation=force_stop stage=completion verified=$completed")
        if (!completed) return recordStep(packageName, "force_stop", "completion", StepResult(StepStatus.FAILED, "強制停止：クリック受付後、対象アプリの停止完了を確認できません"))
        AppLog.i("package=$packageName force_stop=SUCCESS")
        return StepResult(StepStatus.SUCCESS)
    }

    private fun isCompletionVerified(
        packageName: String,
        root: AccessibilityNodeInfo?,
        clickEventVersion: Long,
    ): Boolean {
        val snapshot = navigator.scanAppInfo(root)
        val targetAppInfo = snapshot.matchesTarget
        val buttonDisabled = targetAppInfo && snapshot.forceStop
            ?.let(NodeFinder::clickable)?.isEnabled == false
        val verifiedByUi = forceStopVerified(
            packageStopped = false,
            freshSettingsEvent = service.settingsEventVersion > clickEventVersion,
            targetAppInfo = targetAppInfo,
            buttonDisabled = buttonDisabled,
        )
        // Avoid another PackageManager query once the more immediate Settings UI signal is valid.
        return verifiedByUi || navigator.isPackageStopped(packageName)
    }

    private fun findSafeConfirmation(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (!navigator.isSettingsRoot(root)) return null
        if (NodeFinder.containsAnyLabel(root, resolver.destructiveDataLabels)) return null
        val standardPositive = NodeFinder.findByResourceSuffix(root, setOf("button1"))
        val hasStandardButtonPair = standardPositive != null &&
            NodeFinder.findByResourceSuffix(root, setOf("button2")) != null
        if (hasStandardButtonPair) return standardPositive
        if (!NodeFinder.containsAnyLabel(root, resolver.forceStopDialogLabels)) return null
        return NodeFinder.findByExactLabel(root, resolver.confirmForceStopLabels)
    }

    private fun skipped(packageName: String, reason: String, stage: String = "button"): StepResult {
        return recordStep(packageName, "force_stop", stage, StepResult(StepStatus.SKIPPED, reason))
    }
}
