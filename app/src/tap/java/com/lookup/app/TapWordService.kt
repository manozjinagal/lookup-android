package com.lookup.app

import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.min

/**
 * Tap-any-word mode, for apps that don't let you select text at all (many news apps).
 * Trigger it with the accessibility shortcut. In Settings you can make that shortcut a
 * gesture (for example a two-finger swipe up) instead of a floating button, so nothing
 * stays on screen. Then tap a word: we read the word under your finger from the screen's
 * text (no screenshots) and open the Look Up popup.
 */
class TapWordService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: TapWordService? = null
            private set
        private const val CHUNK = 2000
        private const val MAX_NODES = 4000
    }

    private val handler = Handler(Looper.getMainLooper())
    private var overlay: View? = null
    private var buttonCallback: Any? = null
    private val autoHide = Runnable { hideOverlay() }

    private val wm by lazy { getSystemService(WINDOW_SERVICE) as WindowManager }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val cb = object : AccessibilityButtonController.AccessibilityButtonCallback() {
                override fun onClicked(controller: AccessibilityButtonController) = toggleTapMode()
            }
            accessibilityButtonController.registerAccessibilityButtonCallback(cb)
            buttonCallback = cb
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        hideOverlay()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            (buttonCallback as? AccessibilityButtonController.AccessibilityButtonCallback)?.let {
                accessibilityButtonController.unregisterAccessibilityButtonCallback(it)
            }
        }
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        hideOverlay()
        instance = null
        super.onDestroy()
    }

    fun toggleTapMode() {
        if (overlay != null) hideOverlay() else showOverlay()
    }

    // ---- overlay that catches one tap ----

    @SuppressLint("ClickableViewAccessibility")
    private fun showOverlay() {
        val dp = resources.displayMetrics.density
        val root = FrameLayout(this).apply { setBackgroundColor(0x14000000) }
        val hint = TextView(this).apply {
            text = getString(R.string.tap_hint)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(if (Glass.isDark(context)) 0xFFFFFFFF.toInt() else 0xFF111111.toInt())
            background = Glass.panel(context, false)
            setPadding((18 * dp).toInt(), (10 * dp).toInt(), (18 * dp).toInt(), (10 * dp).toInt())
            setOnClickListener { hideOverlay() }
        }
        root.addView(
            hint,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply { topMargin = (64 * dp).toInt() }
        )
        root.setOnTouchListener { _, ev ->
            if (ev.actionMasked == MotionEvent.ACTION_UP) {
                val x = ev.rawX.toInt()
                val y = ev.rawY.toInt()
                hideOverlay()
                handler.post { lookupAt(x, y) }
            }
            true
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        try {
            wm.addView(root, lp)
            overlay = root
            handler.postDelayed(autoHide, 12_000)
        } catch (e: Exception) {
            toast(R.string.tap_failed)
        }
    }

    private fun hideOverlay() {
        handler.removeCallbacks(autoHide)
        overlay?.let { runCatching { wm.removeView(it) } }
        overlay = null
    }

    // ---- find the word under (x, y) ----

    private fun lookupAt(x: Int, y: Int) {
        val roots = mutableListOf<AccessibilityNodeInfo>()
        runCatching {
            windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                .sortedByDescending { it.layer }
                .forEach { w -> w.root?.let { roots.add(it) } }
        }
        if (roots.isEmpty()) rootInActiveWindow?.let { roots.add(it) }

        for (root in roots) {
            val b = Rect()
            root.getBoundsInScreen(b)
            if (!b.contains(x, y)) continue
            val word = wordAt(root, x, y)
            if (!word.isNullOrBlank()) {
                startActivity(
                    Intent(this, LookupActivity::class.java)
                        .putExtra(LookupActivity.EXTRA_QUERY, word)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                return
            }
        }
        toast(R.string.tap_no_word)
    }

    private fun wordAt(root: AccessibilityNodeInfo, x: Int, y: Int): String? {
        // Every visible node with text under the finger, smallest first. Web pages and some
        // readers report inline runs (like a single "the") with boxes far bigger than the
        // word, so a box containing the finger proves little. Trust a node only when its
        // letter positions put a letter under the finger.
        val hits = mutableListOf<Pair<AccessibilityNodeInfo, Rect>>()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(root)
        var seen = 0
        while (stack.isNotEmpty() && seen < MAX_NODES) {
            val n = stack.removeLast()
            seen++
            val r = Rect()
            n.getBoundsInScreen(r)
            if (!r.contains(x, y)) continue
            if (!n.text.isNullOrBlank() && n.isVisibleToUser) hits.add(n to r)
            for (i in 0 until n.childCount) n.getChild(i)?.let { stack.add(it) }
        }
        hits.sortBy { (_, r) -> r.width().toLong() * r.height() }

        // First a letter exactly under the finger, then (for taps in the gap between
        // letters) the closest letter on that line.
        for (exactOnly in listOf(true, false)) {
            for ((node, _) in hits) {
                val text = node.text?.toString() ?: continue
                val index = charIndexAt(node, text, x, y, exactOnly) ?: continue
                expandToWord(text, index)?.let { return it }
            }
        }
        // No letter positions anywhere: accept a short label, but only one whose box is
        // about one line tall, so a wrapped inline run can't win.
        val oneLine = 48 * resources.displayMetrics.density
        for ((node, r) in hits) {
            if (r.height() > oneLine) continue
            val trimmed = Dictionary.cleanQuery(node.text)
            if (trimmed.isNotEmpty() && trimmed.split(' ').size <= 3) return trimmed
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun charIndexAt(
        node: AccessibilityNodeInfo, text: String, x: Int, y: Int, exactOnly: Boolean,
    ): Int? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
        val key = AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY
        if (!node.availableExtraData.contains(key)) return null
        var nearest: Int? = null
        var nearestDist = Float.MAX_VALUE
        var start = 0
        while (start < text.length) {
            val len = min(CHUNK, text.length - start)
            val args = Bundle().apply {
                putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX, start)
                putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH, len)
            }
            if (!node.refreshWithExtraData(key, args)) break
            val rects = node.extras.getParcelableArray(key) ?: break
            for (i in rects.indices) {
                val rect = rects[i] as? RectF ?: continue
                if (rect.contains(x.toFloat(), y.toFloat())) return start + i
                // Remember the closest letter on the same line, for taps between letters.
                if (y >= rect.top && y <= rect.bottom) {
                    val d = min(abs(x - rect.left), abs(x - rect.right))
                    if (d < nearestDist) { nearestDist = d; nearest = start + i }
                }
            }
            start += len
        }
        if (exactOnly) return null
        val slack = 12 * resources.displayMetrics.density
        return if (nearestDist <= slack) nearest else null
    }

    private fun isWordChar(c: Char): Boolean {
        if (c.isLetterOrDigit()) return true
        val t = Character.getType(c)
        return t == Character.NON_SPACING_MARK.toInt() || t == Character.COMBINING_SPACING_MARK.toInt()
    }

    private fun expandToWord(text: String, index: Int): String? {
        if (index !in text.indices) return null
        var i = index
        if (!isWordChar(text[i])) return null
        var s = i
        while (s > 0 && (isWordChar(text[s - 1]) || (text[s - 1] in "'’-" && s - 2 >= 0 && isWordChar(text[s - 2])))) s--
        i = index
        var e = i + 1
        while (e < text.length && (isWordChar(text[e]) || (text[e] in "'’-" && e + 1 < text.length && isWordChar(text[e + 1])))) e++
        return Dictionary.cleanQuery(text.substring(s, e)).ifBlank { null }
    }

    private fun toast(res: Int) = Toast.makeText(this, res, Toast.LENGTH_SHORT).show()
}
