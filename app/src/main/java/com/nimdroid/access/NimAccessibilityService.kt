package com.nimdroid.access

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.nimdroid.agent.AgentAction
import com.nimdroid.agent.AgentBus
import com.nimdroid.agent.AgentState
import com.nimdroid.data.SettingsStore
import com.nimdroid.overlay.CharacterView
import java.util.ArrayDeque

class NimAccessibilityService : AccessibilityService() {

    private var overlay: View? = null
    private var overlayLabel: TextView? = null
    private var characterView: CharacterView? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        hideOverlay()
        if (instance === this) instance = null
        super.onDestroy()
    }

    // ---------------------------------------------------------------- screen read

    /** Short text form of the visible UI tree, with coordinates normalized to 0..1000. */
    fun screenSummary(): String {
        val root = rootInActiveWindow ?: return ""
        val metrics = getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        val w = metrics.width().coerceAtLeast(1)
        val h = metrics.height().coerceAtLeast(1)
        val out = StringBuilder()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var count = 0
        while (queue.isNotEmpty() && count < 70) {
            val node = queue.removeFirst()
            count++
            val label = (node.text?.toString() ?: node.contentDescription?.toString())?.trim()
            val actionable = node.isClickable || node.isEditable || node.isScrollable
            if (!label.isNullOrBlank() || actionable) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                if (rect.width() > 0 && rect.height() > 0) {
                    val x1 = rect.left * 1000 / w
                    val y1 = rect.top * 1000 / h
                    val x2 = rect.right * 1000 / w
                    val y2 = rect.bottom * 1000 / h
                    out.append('[').append(x1).append(',').append(y1).append(',')
                        .append(x2).append(',').append(y2).append("] ")
                    if (!label.isNullOrBlank()) out.append('"').append(label.take(80)).append("\" ")
                    if (node.isEditable) out.append("EDIT ")
                    if (node.isClickable) out.append("TAP ")
                    if (node.isScrollable) out.append("SCROLL ")
                    out.append('\n')
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return out.toString().take(2000)
    }

    fun currentPackage(): String = rootInActiveWindow?.packageName?.toString().orEmpty()

    // ---------------------------------------------------------------- actions

    fun execute(action: AgentAction): Boolean {
        val bounds = getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        val w = bounds.width().toFloat().coerceAtLeast(1f)
        val h = bounds.height().toFloat().coerceAtLeast(1f)
        fun px(v: Int) = v / 1000f * w
        fun py(v: Int) = v / 1000f * h

        return when (action.type) {
            "tap" -> tap(px(action.x), py(action.y))
            "swipe" -> swipe(px(action.x), py(action.y), px(action.x2), py(action.y2), action.durationMs)
            "scroll" -> scroll(action.direction, action.amount)
            "type" -> typeText(action.text)
            "key" -> when (action.key.lowercase()) {
                "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
                "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
                "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
                else -> false
            }
            else -> true
        }
    }

    private fun tap(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 70))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Int): Boolean {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val duration = durationMs.coerceIn(100, 2000).toLong()
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, duration))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun scroll(direction: String, amount: Int): Boolean {
        val bounds = getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        val cx = bounds.width() / 2f
        val cy = bounds.height() / 2f
        val span = bounds.height() * 0.55f * amount.coerceIn(1, 3)
        return when (direction.lowercase()) {
            "down" -> swipe(cx, cy + span / 2, cx, cy - span / 2, 280)
            "up" -> swipe(cx, cy - span / 2, cx, cy + span / 2, 280)
            "right" -> swipe(cx - span / 2, cy, cx + span / 2, cy, 280)
            else -> swipe(cx + span / 2, cy, cx - span / 2, cy, 280)
        }
    }

    private fun typeText(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    // ---------------------------------------------------------------- overlay

    fun showOverlay() {
        if (overlay != null) return
        val wm = getSystemService(WindowManager::class.java) ?: return

        // Vertical container: character on top, text pill below.
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }

        val settings = SettingsStore(this)
        if (settings.character3d && CharacterView.isSupported(this)) {
            try {
                val view = CharacterView(this).apply {
                    setState(AgentBus.state.value)
                }
                val size = dp(CHARACTER_DP)
                container.addView(view, LinearLayout.LayoutParams(size, size))
                characterView = view
                // If the GL surface never produces a frame, fall back to the text pill.
                mainHandler.postDelayed({
                    if (characterView === view && view.frameCount == 0) {
                        AgentBus.addLog("3D view did not render. Using text pill.")
                        (view.parent as? ViewGroup)?.removeView(view)
                        characterView = null
                    }
                }, 2500)
            } catch (e: Exception) {
                AgentBus.addLog("3D view error: ${e.message}")
                characterView = null
            }
        } else if (settings.character3d) {
            AgentBus.addLog("OpenGL ES 3 is not available. Using text pill.")
        }

        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(6), dp(6), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(0xEE10141C.toInt())
                setStroke(dp(1), 0xFF2A3140.toInt())
            }
        }
        val label = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            text = "Starting"
            setPadding(0, 0, dp(10), 0)
        }
        val stop = Button(this).apply {
            text = "Stop"
            textSize = 13f
            setTextColor(0xFFFF6B6B.toInt())
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener { AgentBus.stopRequest?.invoke() }
        }
        pill.addView(label)
        pill.addView(stop)
        container.addView(pill)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(48)
        }
        try {
            wm.addView(container, params)
            overlay = container
            overlayLabel = label
        } catch (e: Exception) {
            AgentBus.addLog("Overlay error: ${e.message}")
            characterView = null
        }
    }

    fun updateOverlay(text: String) {
        mainHandler.post { overlayLabel?.text = text }
    }

    /** Drives the 3D mascot. Does nothing when the text pill is used. */
    fun updateCharacter(state: AgentState) {
        mainHandler.post { characterView?.setState(state) }
    }

    fun hideOverlay() {
        val view = overlay ?: return
        mainHandler.post {
            characterView = null
            try {
                getSystemService(WindowManager::class.java)?.removeView(view)
            } catch (_: Exception) {
            }
            if (overlay === view) {
                overlay = null
                overlayLabel = null
            }
        }
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        resources.displayMetrics
    ).toInt()

    companion object {
        @Volatile
        var instance: NimAccessibilityService? = null
        private const val CHARACTER_DP = 176

        fun isConnected(): Boolean = instance != null
    }
}
