package com.assistant.lalamoveauto

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.app.KeyguardManager
import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

internal data class DriverFrame(val window: Int, val root: VisibleBlock)
internal class IncompleteTree : RuntimeException()

@Suppress("DEPRECATION")
internal class DriverWindow(private val service: AccessibilityService, private val target: String) {
    private val power = requireNotNull(service.getSystemService(PowerManager::class.java))
    private val lock = requireNotNull(service.getSystemService(KeyguardManager::class.java))
    private val displays = requireNotNull(service.getSystemService(DisplayManager::class.java))

    fun unlocked() = power.isInteractive && !lock.isKeyguardLocked

    private fun rect(node: AccessibilityNodeInfo) = Rect().also(node::getBoundsInScreen).let {
        Box(it.left, it.top, it.right, it.bottom)
    }

    fun display(): Box? {
        val display = displays.getDisplay(Display.DEFAULT_DISPLAY) ?: return null
        val size = Point()
        display.getRealSize(size)
        return Box(0, 0, size.x, size.y)
    }

    private fun focused(): AccessibilityNodeInfo? {
        if (!unlocked()) return null
        val active = service.rootInActiveWindow
        if (active != null) {
            val owner = active.packageName?.toString()
            if (owner == target) return active
            active.recycle()
            if (owner != service.packageName) return null
        }
        val windows = service.windows
        try {
            val front = windows.singleOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused }
            val root = front?.root ?: throw IncompleteTree()
            if (root.packageName?.toString() == target) return root
            root.recycle()
            return null
        } finally { windows.forEach { it.recycle() } }
    }

    fun capture(): DriverFrame? {
        val root = focused() ?: return null
        try {
            val data = Snapshot(target).read(root, emptyList()) ?: throw IncompleteTree()
            return DriverFrame(root.windowId, data)
        } finally { root.recycle() }
    }

    private fun locate(root: AccessibilityNodeInfo, path: List<Int>): AccessibilityNodeInfo? {
        var node = AccessibilityNodeInfo.obtain(root)
        for (index in path) {
            val next = node.getChild(index)
            node.recycle()
            node = next ?: return null
        }
        return node
    }

    fun open(frame: DriverFrame, card: OrderCard, options: Options): Boolean {
        val root = focused() ?: return false
        try {
            if (root.windowId != frame.window || !root.isVisibleToUser) return false
            val row = locate(root, card.block.path) ?: return false
            try {
                if (!row.refresh()) return false
                // RecyclerView can reuse the same node for a different job between two frames.
                val fresh = Snapshot(target, budgetMs = 220).read(row, emptyList()) ?: return false
                if (OrderIdentity.from(fresh).key != card.identity.key ||
                    ScreenOrderCheck.evaluate(fresh, options) != ReadingVerdict.MATCH) return false
                val clickable = if (fresh.interactive) fresh else fresh.walk().filter {
                    it.interactive && it.enabled &&
                        (it.allFields().any { field -> OrderRules.immediate(field.value) } ||
                         (fresh.bounds.width > 0 && it.bounds.width >= fresh.bounds.width * 0.85 &&
                          it.bounds.height >= fresh.bounds.height * 0.8))
                }.firstOrNull()
                if (clickable != null) {
                    val button = locate(row, clickable.path) ?: return false
                    try {
                        if (button.packageName?.toString() != target || !button.isVisibleToUser || !button.isEnabled) return false
                        if (button.isClickable && button.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                    } finally { button.recycle() }
                }
                // Some virtual cards expose text in a non-clickable subtree. Tap the pickup heading.
                val heading = fresh.walk().lastOrNull {
                    it.enabled && it.bounds.width > 0 && it.bounds.height > 0 &&
                        it.fields.any { field -> OrderRules.immediate(field.value) }
                } ?: return false
                val x = heading.bounds.x(0.5f)
                val y = heading.bounds.y(0.5f)
                val point = SwipeLane(x, x, y, 0f)
                if (!fresh.enabled || !fresh.bounds.contains(x, y) || !permitsSwipe(frame, point)) return false
                val tap = Path().apply { moveTo(x, y) }
                return service.dispatchGesture(GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(tap, 0L, 70L)).build(), null, null)
            } finally { row.recycle() }
        } finally { root.recycle() }
    }

    /** Returns false when an IME, dialog, or floating control covers the gesture. */
    fun permitsSwipe(frame: DriverFrame, lane: SwipeLane): Boolean {
        if (FloatingWidgetService.covers(lane.envelope)) return false
        val root = focused() ?: return false
        try {
            if (root.windowId != frame.window || !root.isVisibleToUser || !lane.inside(rect(root))) return false
            val windows = service.windows
            try {
                val current = windows.singleOrNull { it.id == frame.window } ?: return false
                if (current.type != AccessibilityWindowInfo.TYPE_APPLICATION || !current.isFocused) return false
                if (Build.VERSION.SDK_INT >= 30 && current.displayId != Display.DEFAULT_DISPLAY) return false
                return windows.none { other ->
                    other.layer > current.layer && (Build.VERSION.SDK_INT < 30 || other.displayId == current.displayId) &&
                        Rect().also(other::getBoundsInScreen).let { bounds ->
                            lane.envelope.intersects(Box(bounds.left, bounds.top, bounds.right, bounds.bottom))
                        }
                }
            } finally { windows.forEach { it.recycle() } }
        } finally { root.recycle() }
    }

    private inner class Snapshot(val owner: String, budgetMs: Long = 850L) {
        private val deadline = SystemClock.uptimeMillis() + budgetMs
        private var visits = 0

        fun read(node: AccessibilityNodeInfo, path: List<Int>): VisibleBlock? {
            if (++visits > 750 || path.size > 40 || SystemClock.uptimeMillis() >= deadline) throw IncompleteTree()
            if (node.packageName?.toString() != owner || node.isPassword || node.isEditable) return null
            val visible = node.isVisibleToUser
            val id = node.viewIdResourceName.orEmpty().substringAfterLast('/')
            val fields = if (!visible) emptyList() else listOfNotNull(node.text, node.contentDescription)
                .filter { it.length <= 2048 }.flatMap { it.lines() }.map(OrderRules::normalize)
                .filter(String::isNotEmpty).distinct().map { Field(id, it) }
            val children = mutableListOf<VisibleBlock>()
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                try { read(child, path + i)?.let(children::add) } finally { child.recycle() }
            }
            if (!visible && children.isEmpty()) return null
            val bounds = rect(node)
            return VisibleBlock(fields, children, id,
                node.collectionInfo != null || node.className?.toString()?.endsWith("RecyclerView") == true,
                node.collectionItemInfo != null, visible && node.isClickable, bounds.top, path, bounds, node.isEnabled)
        }
    }
}
