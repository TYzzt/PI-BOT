package dev.pibot.android.voice

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.flow.MutableStateFlow

/** No global gestures, arbitrary text, or remote accessibility tree. Re-resolve the node after confirmation. */
class PhoneActionService : AccessibilityService() {
    override fun onServiceConnected() {
        current = this
        available.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() { ScreenLink.service?.cancelAction() }
    override fun onDestroy() {
        if (current === this) {
            current = null
            available.value = false
            ScreenLink.service?.cancelAction()
        }
        super.onDestroy()
    }

    internal data class Window(val id: Int, val app: String)
    internal data class Proposal(val window: Window, val action: String, val target: ScreenTarget, val x: Int, val y: Int, val bounds: Rect)

    companion object {
        private var current: PhoneActionService? = null
        internal val available = MutableStateFlow(false)

        private fun root(): AccessibilityNodeInfo? {
            if (ScreenLink.state.value.mode != "assist") return null
            val service = current ?: return null
            val root = service.rootInActiveWindow ?: return null
            val app = root.packageName?.toString() ?: return null
            if (app == service.packageName || app == "android" || app.startsWith("com.android.") ||
                app.contains("permissioncontroller") || app.contains("packageinstaller")) return null
            return root
        }

        internal fun window(): Window? = root()?.let { Window(it.windowId, it.packageName.toString()) }

        internal fun propose(window: Window, action: String, target: ScreenTarget, x: Int, y: Int): Proposal? {
            val node = find(window, action, target, x, y) ?: return null
            return Proposal(window, action, target, x, y, Rect().also(node::getBoundsInScreen))
        }

        internal fun confirm(p: Proposal): Boolean {
            val node = find(p.window, p.action, p.target, p.x, p.y) ?: return false
            if (Rect().also(node::getBoundsInScreen) != p.bounds) return false
            val code = when (p.action) {
                "tap" -> AccessibilityNodeInfo.ACTION_CLICK
                "scroll_up" -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                "scroll_down" -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                else -> return false
            }
            return node.performAction(code)
        }

        private fun find(window: Window, action: String, target: ScreenTarget, x: Int, y: Int): AccessibilityNodeInfo? {
            val root = root() ?: return null
            if (window != Window(root.windowId, root.packageName.toString())) return null
            var budget = 180
            fun visit(node: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
                if (--budget < 0 || depth > 24 || !node.isVisibleToUser || !node.isEnabled ||
                    node.isPassword || node.isEditable || node.packageName?.toString() != window.app ||
                    !Rect().also(node::getBoundsInScreen).contains(x, y)) return null
                for (i in 0 until node.childCount) {
                    if (budget <= 0) return null
                    val child = node.getChild(i) ?: continue
                    visit(child, depth + 1)?.let { return it }
                }
                return when (action) {
                    "tap" -> node.takeIf {
                        val label = it.text?.toString() ?: it.contentDescription?.toString().orEmpty()
                        it.isClickable && ScreenPolicy.permitsClick(target.label, label)
                    }
                    "scroll_up", "scroll_down" -> node.takeIf { it.isScrollable }
                    else -> null
                }
            }
            return visit(root, 0)
        }
    }
}
