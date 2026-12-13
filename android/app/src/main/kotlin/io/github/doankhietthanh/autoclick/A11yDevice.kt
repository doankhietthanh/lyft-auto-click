package io.github.doankhietthanh.autoclick

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import io.github.doankhietthanh.autoclick.engine.Bounds
import io.github.doankhietthanh.autoclick.engine.Device
import io.github.doankhietthanh.autoclick.engine.Direction
import io.github.doankhietthanh.autoclick.engine.Snapshot
import io.github.doankhietthanh.autoclick.engine.SnapshotParser
import io.github.doankhietthanh.autoclick.engine.Tap
import io.github.doankhietthanh.autoclick.engine.UiNode
import io.github.doankhietthanh.autoclick.engine.UiWindow
import io.github.doankhietthanh.autoclick.engine.WindowKind
import kotlin.coroutines.resume
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Swipe on the map, as fractions of the screen. main.txt swiped at
 * (500..750, 1000) px; y = 1000 px hits "Search this area" when the ride panel
 * is expanded (Phase 0: button at y 967..1080), so the default is higher on the
 * map, below the header tabs (y ≈ 363 px).
 */
data class SwipeSpec(
    val y: Float = 0.30f,
    val leftX: Float = 0.46f,
    val rightX: Float = 0.69f,
    val durationMs: Long = 120,
)

/** [Device] backed by the accessibility service: window tree, ACTION_CLICK, gestures. */
class A11yDevice(
    private val service: AccessibilityService,
    private val swipeSpec: SwipeSpec = SwipeSpec(),
    private val parser: SnapshotParser = SnapshotParser(),
) : Device {
    private val changes = Channel<Unit>(Channel.CONFLATED)

    /** Called from onAccessibilityEvent: the UI may have changed. */
    fun signal() {
        changes.trySend(Unit)
    }

    override fun snapshot(): Snapshot {
        val windows = try {
            service.windows
        } catch (e: RuntimeException) {
            return Snapshot.NOT_VISIBLE
        }
        return parser.parse(windows.map(::toUiWindow))
    }

    override fun describe(): String {
        val windows = try {
            service.windows
        } catch (e: RuntimeException) {
            return "getWindows() lỗi: $e"
        }
        if (windows.isEmpty()) return "[] (getWindows() rỗng)"
        return windows.sortedByDescending { it.layer }.joinToString(prefix = "[", postfix = "]") { w ->
            val type = when (w.type) {
                AccessibilityWindowInfo.TYPE_APPLICATION -> "APP"
                AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> "A11Y_OVERLAY"
                AccessibilityWindowInfo.TYPE_SYSTEM -> "SYSTEM"
                AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "IME"
                AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER -> "DIVIDER"
                AccessibilityWindowInfo.TYPE_MAGNIFICATION_OVERLAY -> "MAGNIFIER"
                else -> "type${w.type}"
            }
            val root = w.root
            "$type layer=${w.layer} title=${w.title} pkg=${root?.packageName ?: "-"} root=${if (root == null) "null" else "${root.childCount}ch"} active=${w.isActive}"
        }
    }

    override suspend fun awaitChange(timeoutMs: Long) {
        withTimeoutOrNull(timeoutMs) { changes.receive() }
    }

    override suspend fun click(tap: Tap): Boolean {
        val node = tap.node ?: return false
        val info = node.handle as? AccessibilityNodeInfo
        if (info != null) {
            // The node is gone (screen changed since the snapshot): never tap
            // its old position blindly.
            if (!info.refresh()) return false
            if (info.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        }
        return tapAt(node.bounds)
    }

    override suspend fun swipe(direction: Direction): Boolean {
        val (w, h) = screenSize()
        val y = h * swipeSpec.y
        val (fromX, toX) = when (direction) {
            Direction.RIGHT -> w * swipeSpec.leftX to w * swipeSpec.rightX
            Direction.LEFT -> w * swipeSpec.rightX to w * swipeSpec.leftX
        }
        val path = Path().apply {
            moveTo(fromX, y)
            lineTo(toX, y)
        }
        return dispatch(path, swipeSpec.durationMs)
    }

    override suspend fun back() {
        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
    }

    private suspend fun tapAt(b: Bounds): Boolean {
        if (b.right <= b.left || b.bottom <= b.top) return false
        val path = Path().apply { moveTo(b.centerX.toFloat(), b.centerY.toFloat()) }
        return dispatch(path, 10)
    }

    private suspend fun dispatch(path: Path, durationMs: Long): Boolean =
        suspendCancellableCoroutine { cont ->
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
                .build()
            val callback = object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription) {
                    if (cont.isActive) cont.resume(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription) {
                    if (cont.isActive) cont.resume(false)
                }
            }
            if (!service.dispatchGesture(gesture, callback, null) && cont.isActive) cont.resume(false)
        }

    private fun screenSize(): Pair<Int, Int> {
        val wm = service.getSystemService(WindowManager::class.java)
        if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.maximumWindowMetrics.bounds
            return b.width() to b.height()
        }
        val dm = service.resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }

    private fun toUiWindow(window: AccessibilityWindowInfo): UiWindow {
        val kind = when (window.type) {
            AccessibilityWindowInfo.TYPE_APPLICATION -> WindowKind.APP
            AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> WindowKind.OVERLAY
            else -> WindowKind.SYSTEM
        }
        if (kind != WindowKind.APP) return UiWindow(kind, null, window.layer, null)
        val root = if (Build.VERSION.SDK_INT >= 33) {
            window.getRoot(AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_HYBRID)
        } else {
            window.root
        }
        val pkg = root?.packageName?.toString()
        // Only Lyft's trees are walked; other apps just need their package name.
        val tree = if (pkg == SnapshotParser.LYFT_PACKAGE) root?.let { toUiNode(it, 0) } else UiNode()
        return UiWindow(kind, pkg, window.layer, tree)
    }

    private fun toUiNode(info: AccessibilityNodeInfo, depth: Int): UiNode {
        val rect = Rect().also(info::getBoundsInScreen)
        val children = if (depth >= MAX_DEPTH) emptyList() else (0 until info.childCount).mapNotNull { i ->
            info.getChild(i)?.takeIf { it.isVisibleToUser }?.let { toUiNode(it, depth + 1) }
        }
        return UiNode(
            text = info.text?.toString(),
            contentDescription = info.contentDescription?.toString(),
            viewId = info.viewIdResourceName,
            className = info.className?.toString(),
            isClickable = info.isClickable,
            isEnabled = info.isEnabled,
            bounds = Bounds(rect.left, rect.top, rect.right, rect.bottom),
            children = children,
            handle = info,
        )
    }

    private companion object {
        const val MAX_DEPTH = 80
    }
}
