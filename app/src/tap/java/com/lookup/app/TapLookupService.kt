package com.lookup.app

import android.accessibilityservice.AccessibilityService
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
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView

/**
 * For apps whose text menu has no Look Up. Nothing shows on screen until you select a word;
 * then a small "Look Up" chip appears next to it for a few seconds. Tap the chip to open
 * the popup. The service only reads the text you selected.
 */
class TapLookupService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: TapLookupService? = null
            private set
        private const val SHOW_MS = 5000L
        private const val MAX_WORDS = 6
    }

    private val handler = Handler(Looper.getMainLooper())
    private var chip: TextView? = null
    private var selected = ""
    private val autoHide = Runnable { hideChip() }

    private val wm by lazy { getSystemService(WINDOW_SERVICE) as WindowManager }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        if (event.packageName == packageName) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED -> onSelection(event)
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> if (copyButton == null) hideChip()
            // Apps that show web pages often don't report the selection itself, but they do
            // show the system's Copy / Share / Select all bar. Watch for that bar instead.
            AccessibilityEvent.TYPE_WINDOWS_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> handler.post { checkForCopyBar() }
            // You tapped Copy yourself, or an app's own copy button said "Copied".
            AccessibilityEvent.TYPE_VIEW_CLICKED -> if (isCopyLabel(event.text.joinToString(" ")) ||
                isCopyLabel(event.contentDescription)) showClipboardChip()
            AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED ->
                if (event.text.joinToString(" ").contains("copied", ignoreCase = true)) showClipboardChip()
        }
    }

    // ---- fallback: the Copy bar / the clipboard ----

    private var copyButton: AccessibilityNodeInfo? = null
    private var fromClipboard = false

    private fun isCopyLabel(text: CharSequence?): Boolean {
        val t = text?.toString()?.trim() ?: return false
        return t.equals(getString(android.R.string.copy), ignoreCase = true) || t.equals("Copy", ignoreCase = true)
    }

    private fun checkForCopyBar() {
        if (chip != null && selected.isNotEmpty()) return // the selection already gave us a word
        val button = findCopyButton()
        if (button != null) {
            if (copyButton != null && chip != null) { copyButton = button; return } // already showing
            copyButton = button
            fromClipboard = false
            showChip("", null, copyMode = true)
        } else if (copyButton != null) {
            copyButton = null
            hideChip()
        }
    }

    /** The Copy button of a small floating text toolbar, if one is on screen. */
    private fun findCopyButton(): AccessibilityNodeInfo? {
        val maxBarHeight = 160 * resources.displayMetrics.density
        val wins = runCatching { windows }.getOrNull() ?: return null
        for (w in wins) {
            val b = Rect().also { w.getBoundsInScreen(it) }
            if (b.height() > maxBarHeight) continue
            val root = w.root ?: continue
            val stack = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
            var seen = 0
            while (stack.isNotEmpty() && seen < 200) {
                val n = stack.removeLast()
                seen++
                if (n.isClickable && (isCopyLabel(n.text) || isCopyLabel(n.contentDescription))) return n
                for (i in 0 until n.childCount) n.getChild(i)?.let { stack.add(it) }
            }
        }
        return null
    }

    private fun showClipboardChip() {
        copyButton = null
        fromClipboard = true
        showChip("", null, copyMode = true)
    }

    private fun onSelection(event: AccessibilityEvent) {
        if (event.isPassword) return hideChip()
        val from = minOf(event.fromIndex, event.toIndex)
        val to = maxOf(event.fromIndex, event.toIndex)
        if (from < 0 || to <= from) return hideChip()

        val source = event.source
        val text: CharSequence = source?.text
            ?: event.text.joinToString("").takeIf { it.isNotEmpty() }
            ?: return hideChip()
        if (to > text.length) return hideChip()

        val word = Dictionary.cleanQuery(text.subSequence(from, to))
        if (word.isEmpty() || word.split(' ').size > MAX_WORDS) return hideChip()
        showChip(word, anchorFor(source, from, to))
    }

    /** Screen box of the selected text if the app reports it, else the whole view's box. */
    @Suppress("DEPRECATION")
    private fun anchorFor(node: AccessibilityNodeInfo?, from: Int, to: Int): Rect? {
        node ?: return null
        val box = Rect().also { node.getBoundsInScreen(it) }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return box
        val key = AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY
        if (!node.availableExtraData.contains(key)) return box
        val args = Bundle().apply {
            putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX, from)
            putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH, minOf(to - from, 200))
        }
        if (!node.refreshWithExtraData(key, args)) return box
        val rects = node.extras.getParcelableArray(key) ?: return box
        val union = RectF()
        for (r in rects) (r as? RectF)?.let { if (union.isEmpty) union.set(it) else union.union(it) }
        if (union.isEmpty) return box
        return Rect(union.left.toInt(), union.top.toInt(), union.right.toInt(), union.bottom.toInt())
    }

    private fun showChip(word: String, anchor: Rect?, copyMode: Boolean = false) {
        selected = word
        if (!copyMode) {
            copyButton = null
            fromClipboard = false
        }
        val dp = resources.displayMetrics.density
        val view = chip ?: TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(if (Glass.isDark(context)) 0xFFFFFFFF.toInt() else 0xFF111111.toInt())
            background = Glass.panel(context, false)
            setPadding((16 * dp).toInt(), (9 * dp).toInt(), (16 * dp).toInt(), (9 * dp).toInt())
            elevation = 6 * dp
            setOnClickListener { open() }
        }
        view.text = getString(if (copyMode) R.string.chip_label_copy else R.string.chip_label)

        val screen = resources.displayMetrics
        val chipH = (44 * dp).toInt()
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (anchor != null && !anchor.isEmpty) {
                // Just below the selected word (the app's own copy/share bar sits above it).
                x = (anchor.left).coerceIn(0, maxOf(0, screen.widthPixels - (140 * dp).toInt()))
                val below = anchor.bottom + (28 * dp).toInt()
                y = if (below + chipH < screen.heightPixels - (48 * dp).toInt()) below
                else maxOf(0, anchor.top - chipH - (56 * dp).toInt())
            } else {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = (96 * dp).toInt()
            }
        }
        try {
            if (chip == null) wm.addView(view, lp) else wm.updateViewLayout(view, lp)
            chip = view
        } catch (e: Exception) {
            chip = null
            return
        }
        handler.removeCallbacks(autoHide)
        handler.postDelayed(autoHide, SHOW_MS)
    }

    private fun open() {
        val word = selected
        val copy = copyButton
        val clipboard = fromClipboard
        hideChip()
        if (word.isEmpty()) {
            if (copy != null) {
                // Press the app's own Copy for you, then read the clipboard from the popup.
                copy.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                handler.postDelayed({ openFromClipboard() }, 250)
            } else if (clipboard) {
                openFromClipboard()
            }
            return
        }
        startActivity(
            Intent(this, LookupActivity::class.java)
                .putExtra(LookupActivity.EXTRA_QUERY, word)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    private fun openFromClipboard() {
        startActivity(
            Intent(this, LookupActivity::class.java)
                .putExtra(LookupActivity.EXTRA_FROM_CLIPBOARD, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    private fun hideChip() {
        copyButton = null
        fromClipboard = false
        handler.removeCallbacks(autoHide)
        chip?.let { runCatching { wm.removeView(it) } }
        chip = null
        selected = ""
    }

    override fun onInterrupt() = hideChip()

    override fun onUnbind(intent: Intent?): Boolean {
        hideChip()
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        hideChip()
        instance = null
        super.onDestroy()
    }
}
