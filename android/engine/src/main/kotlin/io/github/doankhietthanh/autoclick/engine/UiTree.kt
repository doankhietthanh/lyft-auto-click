package io.github.doankhietthanh.autoclick.engine

/** Screen rectangle in pixels, same convention as Android's Rect. */
data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2

    fun contains(other: Bounds): Boolean =
        other.left >= left && other.top >= top && other.right <= right && other.bottom <= bottom
}

/**
 * Platform-neutral copy of one accessibility node. The Android side builds it
 * from AccessibilityNodeInfo in a single traversal; tests build it from the
 * `uiautomator dump` XML captured in Phase 0.
 *
 * [handle] is whatever the platform needs to act on the node later
 * (AccessibilityNodeInfo on Android, null in tests).
 */
class UiNode(
    val text: String? = null,
    val contentDescription: String? = null,
    val viewId: String? = null,
    val className: String? = null,
    val isClickable: Boolean = false,
    val isEnabled: Boolean = true,
    val bounds: Bounds = Bounds(0, 0, 0, 0),
    val children: List<UiNode> = emptyList(),
    val handle: Any? = null,
) {
    var parent: UiNode? = null
        private set

    init {
        children.forEach { it.parent = this }
    }

    /** Visible label: text first, then content description. */
    val label: String? get() = text?.takeIf { it.isNotBlank() } ?: contentDescription?.takeIf { it.isNotBlank() }

    /** Matches `primary_button` as well as `com.lyft.android.driver:id/primary_button`. */
    fun hasId(id: String): Boolean = viewId == id || viewId?.endsWith("/$id") == true

    /** Depth-first walk over this node and all descendants. */
    fun walk(): Sequence<UiNode> = sequence {
        yield(this@UiNode)
        children.forEach { yieldAll(it.walk()) }
    }

    /** The node an ACTION_CLICK should go to: itself or the nearest clickable ancestor. */
    fun clickTarget(maxUp: Int): UiNode? {
        var cur: UiNode? = this
        var depth = 0
        while (cur != null && depth <= maxUp) {
            if (cur.isClickable && cur.isEnabled) return cur
            cur = cur.parent
            depth++
        }
        return null
    }

    override fun toString(): String =
        "UiNode(${className?.substringAfterLast('.')}, id=$viewId, label=$label, clickable=$isClickable, $bounds)"
}

enum class WindowKind {
    /** A window of an app (the Lyft main screen, a Lyft dialog, any other app). */
    APP,

    /** Accessibility overlays, including this app's own floating button. */
    OVERLAY,

    /** Status bar, navigation bar, IME, etc. */
    SYSTEM,
}

/** One on-screen window. Higher [layer] is closer to the user. */
data class UiWindow(
    val kind: WindowKind,
    val packageName: String?,
    val layer: Int,
    val root: UiNode?,
)
