// Modified by satosamo on 2026-12-17 for Deskflow Wi-Fi.
package com.itesaurabh.deskflowclient

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.GestureDescription.StrokeDescription
import android.content.Context
import android.net.ConnectivityManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.net.Socket
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * The accessibility backend, and the host for the socket thread. An enabled AccessibilityService
 * is already system-bound and long-lived, so there is no foreground service here.
 *
 * Android 13+ can type directly into the active editor. Older devices and fields without
 * an input connection use editable accessibility nodes.
 */
class InjectorService : AccessibilityService(), Injector {

    companion object {
        private const val TAG = "InjectorService"

        /** How long each drag segment lasts. Short keeps the cursor responsive. */
        private const val SEGMENT_MS = 40L
        private const val WHEEL_MS = 100L

        /** Screen pixels travelled per wheel notch (120 units). */
        private const val WHEEL_PX_PER_NOTCH = 220f

        @Volatile
        var instance: InjectorService? = null
            private set

        /**
         * A connect requested before the service had bound. The system restarts an enabled service
         * in a fresh process, and the activity can reach Connect first.
         */
        @Volatile
        var pendingConnect: PendingConnect? = null

        /**
         * How long a burst of keystrokes keeps using the shadow buffer before re-reading the
         * focused field.
         */
        private const val RESYNC_MS = 400L

        /** Shift_L..Hyper_R, plus the three lock keys. Sent as key presses, meaningless to us. */
        private val MODIFIER_KEY_IDS = (0xEFE1..0xEFEE) + listOf(0xEF14, 0xEF7E, 0xEF7F)
    }

    data class PendingConnect(val host: String, val port: Int, val name: String, val useTls: Boolean)

    private val main = Handler(Looper.getMainLooper())
    private var client: DeskflowClient? = null

    private lateinit var windows: WindowManager
    private var cursor: CursorView? = null

    override var screenWidth = 0
        private set
    override var screenHeight = 0
        private set

    // Apply motion and button events in order on the main thread. A queued press
    // must use the position at button-down, even if another move has arrived.
    private var cx = 0f
    private var cy = 0f

    // Shadow of the focused text field, main thread only. See syncBuffer.
    private var editNode: AccessibilityNodeInfo? = null
    private var editStamp = 0L
    private var bufText = ""
    private var bufStart = 0
    private var bufEnd = 0

    // Gesture state, main thread only.
    private var stroke: StrokeDescription? = null
    private var inFlight = false
    private var pendingUp = false
    private var lastX = 0f
    private var lastY = 0f
    private var jitter = 1f

    override fun onServiceConnected() {
        instance = this
        windows = getSystemService(WindowManager::class.java)
        val bounds = windows.currentWindowMetrics.bounds
        screenWidth = bounds.width()
        screenHeight = bounds.height()
        cx = screenWidth / 2f
        cy = screenHeight / 2f
        addOverlay()
        Logs.add("accessibility service enabled, screen ${screenWidth}x$screenHeight")
        ClientState.report("Ready to connect")

        pendingConnect?.let {
            pendingConnect = null
            Logs.add("service bound, running the queued connect")
            connect(it.host, it.port, it.name, it.useTls)
        }
    }

    override fun onDestroy() {
        Logs.add("accessibility service stopped")
        disconnect()
        removeOverlay()
        instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Focus or window moved: whatever we thought we were editing is no longer it.
        when (event?.eventType) {
            AccessibilityEvent.TYPE_VIEW_FOCUSED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> editNode = null
        }
    }

    override fun onInterrupt() = Unit

    // -- connection ------------------------------------------------------------------------

    fun connect(host: String, port: Int, name: String, useTls: Boolean) {
        disconnect()
        KeepAliveService.start(this)
        val app = applicationContext
        val secure = if (useTls) { socket: Socket -> Tls.wrap(app, socket, host, port) } else null
        client = DeskflowClient(
            connectivity = app.getSystemService(ConnectivityManager::class.java),
            host = host,
            port = port,
            clientName = name,
            injector = this,
            secure = secure
        ).also { it.start() }
    }

    fun disconnect() {
        pendingConnect = null
        // A cancelled retry can exit from sleep without another socket callback.
        ClientState.disconnect()
        client?.disconnect()
        client = null
        KeepAliveService.stop(this)
    }

    val isConnected: Boolean
        get() = client?.isAlive == true

    // -- cursor overlay --------------------------------------------------------------------

    private fun addOverlay() {
        if (cursor != null) return
        val view = CursorView(this)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        // Accessibility gestures use full display coordinates, including the
        // status bar and the area alongside the camera cutout.
        lp.setFitInsetsTypes(0)
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        view.visibility = View.GONE
        windows.addView(view, lp)
        cursor = view
    }

    private fun removeOverlay() {
        cursor?.let { windows.removeView(it) }
        cursor = null
    }

    // -- Injector --------------------------------------------------------------------------

    override fun enter(x: Int, y: Int) {
        main.post {
            setCursor(x.toFloat(), y.toFloat())
            cursor?.visibility = View.VISIBLE
        }
    }

    override fun leave() {
        main.post {
            releaseStroke()
            cursor?.visibility = View.GONE
        }
    }

    override fun moveTo(x: Int, y: Int) {
        main.post { setCursor(x.toFloat(), y.toFloat()) }
    }

    override fun moveBy(dx: Int, dy: Int) {
        main.post { setCursor(cx + dx, cy + dy) }
    }

    private fun setCursor(x: Float, y: Float) {
        cx = x.coerceIn(0f, (screenWidth - 1).toFloat())
        cy = y.coerceIn(0f, (screenHeight - 1).toFloat())
        cursor?.moveTo(cx, cy)
        strokeStep()
    }

    override fun mouseDown(button: Int) {
        when (button) {
            1 -> main.post { startStroke() }
            3 -> performGlobalAction(GLOBAL_ACTION_BACK)
            else -> Log.d(TAG, "ignoring button $button")
        }
    }

    override fun mouseUp(button: Int) {
        if (button != 1) return
        main.post {
            if (stroke != null) {
                pendingUp = true
                strokeStep()
            }
        }
    }

    override fun wheel(dx: Int, dy: Int) {
        if (dy == 0) return
        main.post { swipe(dy) }
    }

    override fun keyDown(id: Int, mask: Int) {
        // Posting keeps the server's ordering; the shadow buffer in applyKey is what keeps a fast
        // burst from losing characters.
        main.post { applyKey(id, mask) }
    }

    // -- gestures --------------------------------------------------------------------------

    private val gestureCallback = object : GestureResultCallback() {
        override fun onCompleted(gestureDescription: GestureDescription?) {
            inFlight = false
            strokeStep()
        }

        override fun onCancelled(gestureDescription: GestureDescription?) {
            inFlight = false
            releaseStroke()
        }
    }

    private fun startStroke() {
        if (stroke != null) return
        lastX = cx
        lastY = cy
        pendingUp = false
        val path = Path().apply {
            moveTo(lastX, lastY)
            lineTo(lastX + 1f, lastY)
        }
        lastX += 1f
        val opened = StrokeDescription(path, 0, SEGMENT_MS, true)
        stroke = opened
        dispatch(opened)
    }

    /**
     * Extend, or finish, the stroke opened by the last button-down. Continuing at the same point
     * keeps a held button alive, which is what makes press-and-hold and slow drags survive; the
     * one-pixel alternating jitter exists because StrokeDescription rejects an empty path.
     */
    private fun strokeStep() {
        val current = stroke ?: return
        if (inFlight) return

        var tx = cx
        var ty = cy
        if (tx == lastX && ty == lastY) {
            ty = (ty + jitter).coerceIn(0f, (screenHeight - 1).toFloat())
            jitter = -jitter
        }
        val path = Path().apply {
            moveTo(lastX, lastY)
            lineTo(tx, ty)
        }

        val next = try {
            current.continueStroke(path, 0, SEGMENT_MS, !pendingUp)
        } catch (e: RuntimeException) {
            Log.w(TAG, "stroke continuation rejected", e)
            releaseStroke()
            return
        }

        lastX = tx
        lastY = ty
        if (pendingUp) {
            stroke = null
            pendingUp = false
        } else {
            stroke = next
        }
        dispatch(next)
    }

    private fun dispatch(s: StrokeDescription) {
        inFlight = true
        dispatchGesture(GestureDescription.Builder().addStroke(s).build(), gestureCallback, main)
    }

    private fun releaseStroke() {
        stroke = null
        pendingUp = false
    }

    private fun swipe(wheelDelta: Int) {
        // A wheel scroll away from the user moves content up, which is a finger swipe downwards.
        if (stroke != null) return
        val maxY = (screenHeight - 1).toFloat()
        val distance = wheelDelta / 120f * WHEEL_PX_PER_NOTCH
        val startY = cy.coerceIn(maxY * 0.2f, maxY * 0.8f)
        val endY = (startY + distance).coerceIn(0f, maxY)
        if (startY == endY) return

        val path = Path().apply {
            moveTo(cx, startY)
            lineTo(cx, endY)
        }
        dispatchGesture(
            GestureDescription.Builder().addStroke(StrokeDescription(path, 0, WHEEL_MS)).build(),
            null,
            main
        )
    }

    // -- keyboard --------------------------------------------------------------------------

    private fun applyKey(id: Int, modifiers: Int) {
        if (id in MODIFIER_KEY_IDS) return

        if (id == KeyId.ESCAPE) {
            performGlobalAction(GLOBAL_ACTION_BACK)
            return
        }

        val mask = editorModifiers(modifiers)
        if (Build.VERSION.SDK_INT >= 33 && sendToEditor(id, mask)) {
            editNode = null
            bufText = ""
            return
        }

        if (mask and KeyModifier.SHORTCUT != 0) {
            shortcut(id, mask)
            return
        }

        val node = editableFocus() ?: return
        syncBuffer(node)

        when {
            id == KeyId.RETURN -> node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)

            id == KeyId.LEFT -> select(node, (bufStart - 1).coerceAtLeast(0))
            id == KeyId.RIGHT -> select(node, (bufEnd + 1).coerceAtMost(bufText.length))
            id == KeyId.HOME -> select(node, 0)
            id == KeyId.END -> select(node, bufText.length)

            id == KeyId.BACKSPACE -> {
                if (bufStart == bufEnd) {
                    if (bufStart == 0) return
                    bufStart--
                }
                splice(node, "")
            }

            id == KeyId.DELETE -> {
                if (bufStart == bufEnd) {
                    if (bufEnd == bufText.length) return
                    bufEnd++
                }
                splice(node, "")
            }

            KeyId.isPrintable(id) -> splice(node, String(Character.toChars(id)))

            else -> Logs.warn("unsupported editing key")
        }
    }

    // Global shortcuts and the fallback for editors without an input connection.
    private fun shortcut(id: Int, mask: Int) {
        val letter = shortcutLetter(id)

        if (mask and (KeyModifier.META or KeyModifier.SUPER) != 0) {
            when (letter) {
                KeyId.TAB -> performGlobalAction(GLOBAL_ACTION_RECENTS)
                'h'.code -> performGlobalAction(GLOBAL_ACTION_HOME)
                else -> Logs.warn("unsupported Meta shortcut")
            }
            return
        }

        if (mask and KeyModifier.ALT != 0) {
            when (letter) {
                KeyId.TAB -> performGlobalAction(GLOBAL_ACTION_RECENTS)
                else -> Logs.warn("unsupported Alt shortcut")
            }
            return
        }

        val node = editableFocus() ?: return
        syncBuffer(node)
        when (letter) {
            'a'.code -> {
                bufStart = 0
                bufEnd = bufText.length
                pushSelection(node)
            }

            'c'.code -> node.performAction(AccessibilityNodeInfo.ACTION_COPY)

            'x'.code -> {
                node.performAction(AccessibilityNodeInfo.ACTION_CUT)
                editNode = null // the field's text changed underneath us
            }

            'v'.code -> {
                node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                editNode = null
            }

            else -> Logs.warn("unsupported Ctrl shortcut")
        }
    }

    private fun editableFocus(): AccessibilityNodeInfo? {
        val node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (node == null || !node.isEditable) {
            Logs.warn("no editable field focused")
            return null
        }
        return node
    }

    /**
     * Re-reading the node's text on every keystroke is what lost characters: ACTION_SET_TEXT is an
     * async round-trip to the other process, so a key arriving before the previous one landed read
     * stale text and clobbered it. Instead we keep a shadow of the field and only re-read when the
     * focus moved or the user has had a quiet moment to edit it themselves.
     *
     * ponytail: within RESYNC_MS we win any conflict, so a fast burst also overwrites autocorrect.
     * Sync on the text-changed event instead if that ever bites.
     */
    private fun syncBuffer(node: AccessibilityNodeInfo) {
        val now = SystemClock.uptimeMillis()
        if (node == editNode && now - editStamp < RESYNC_MS) {
            editStamp = now
            return
        }

        editNode = node
        editStamp = now
        bufText = if (isShowingHint(node)) "" else node.text?.toString() ?: ""
        val start = node.textSelectionStart
        val end = node.textSelectionEnd
        if (start in 0..bufText.length && end in 0..bufText.length) {
            bufStart = minOf(start, end)
            bufEnd = maxOf(start, end)
        } else {
            bufStart = bufText.length
            bufEnd = bufText.length
        }
    }

    /**
     * An empty field reports its placeholder as its text, so without this the first keystroke gets
     * appended to the placeholder and the whole thing is written back as the value; typing "bing"
     * into a URL bar lands "Search Brave or type URLbing".
     *
     * The flag is what TextView sets; the equality check covers fields that fill in hintText but
     * leave the flag alone.
     */
    private fun isShowingHint(node: AccessibilityNodeInfo): Boolean {
        if (node.isShowingHintText) return true
        val hint = node.hintText ?: return false
        return hint.isNotEmpty() && hint.toString() == node.text?.toString()
    }

    private fun splice(node: AccessibilityNodeInfo, typed: String) {
        bufText = bufText.substring(0, bufStart) + typed + bufText.substring(bufEnd)
        bufStart += typed.length
        bufEnd = bufStart

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, bufText)
        }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            Logs.warn("ACTION_SET_TEXT refused")
            editNode = null
            return
        }
        pushSelection(node)
    }

    private fun select(node: AccessibilityNodeInfo, caret: Int) {
        bufStart = caret
        bufEnd = caret
        pushSelection(node)
    }

    private fun pushSelection(node: AccessibilityNodeInfo) {
        val args = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, bufStart)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, bufEnd)
        }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args)
    }
}

/** Full-screen, untouchable overlay that draws the arrow wherever the server put the cursor. */
private class CursorView(context: Context) : View(context) {
    private val origin = IntArray(2)
    private var px = 0f
    private var py = 0f

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val arrow = Path()

    fun moveTo(x: Float, y: Float) {
        px = x
        py = y
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        // Account for any remaining window offset on devices that still inset overlays.
        getLocationOnScreen(origin)
        val saved = canvas.save()
        canvas.translate(-origin[0].toFloat(), -origin[1].toFloat())
        arrow.reset()
        arrow.moveTo(px, py)
        arrow.lineTo(px, py + 34f)
        arrow.lineTo(px + 9f, py + 26f)
        arrow.lineTo(px + 15f, py + 39f)
        arrow.lineTo(px + 22f, py + 36f)
        arrow.lineTo(px + 16f, py + 23f)
        arrow.lineTo(px + 26f, py + 22f)
        arrow.close()
        canvas.drawPath(arrow, fill)
        canvas.drawPath(arrow, outline)
        canvas.restoreToCount(saved)
    }
}
