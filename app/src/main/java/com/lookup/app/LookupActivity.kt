package com.lookup.app

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.function.Consumer
import kotlin.math.min

/**
 * The "Look Up" popup: a small floating glass window that scrolls inside.
 * Opened from the text-selection menu (PROCESS_TEXT), Share, the Quick Settings tile
 * (reads the clipboard), tap-a-word mode, or the app's own search box.
 */
class LookupActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_QUERY = "com.lookup.app.QUERY"
        const val EXTRA_FROM_CLIPBOARD = "com.lookup.app.FROM_CLIPBOARD"
        private const val HINDI_TINT = 0xFFFF9F43.toInt()
        private const val ENGLISH_TINT = 0xFF4D8DFF.toInt()
    }

    private lateinit var speaker: Speaker
    private var job: Job? = null
    private var waitingForClipboard = false
    private var blurListener: Consumer<Boolean>? = null

    private lateinit var scroll: MaxHeightScrollView
    private lateinit var wordView: TextView
    private lateinit var phoneticView: TextView
    private lateinit var loadingView: View
    private lateinit var messageView: TextView
    private lateinit var contentView: LinearLayout
    private lateinit var speakWordButton: TextView
    private lateinit var hindiStatus: TextView

    /** Hindi lines under each definition, filled in once the translation arrives. */
    private val hindiSlots = mutableListOf<Triple<Sense, TextView, TextView?>>()

    private var currentQuery = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        speaker = Speaker(this)
        setupGlassWindow()
        setContentView(R.layout.popup_lookup)
        setFinishOnTouchOutside(true)

        scroll = findViewById(R.id.scroll)
        wordView = findViewById(R.id.word)
        phoneticView = findViewById(R.id.phonetic)
        loadingView = findViewById(R.id.loading)
        messageView = findViewById(R.id.message)
        contentView = findViewById(R.id.content)
        speakWordButton = findViewById(R.id.speak_word)
        hindiStatus = findViewById(R.id.hindi_status)

        val close = findViewById<TextView>(R.id.close)
        val google = findViewById<TextView>(R.id.search_google)
        speakWordButton.background = Glass.button(this, accent = true)
        close.background = Glass.button(this)
        google.background = Glass.button(this)
        close.setOnClickListener { finish() }
        google.setOnClickListener { searchGoogle() }

        sizeWindow()
        handleIntent(intent)
    }

    // ---- window: size, glass and blur ----

    private fun setupGlassWindow() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            window.setBackgroundDrawable(Glass.panel(this, windowManager.isCrossWindowBlurEnabled))
            window.setBackgroundBlurRadius(dp(36))
            // Blur can switch off at any time (battery saver etc.): make the glass more solid then.
            val listener = Consumer<Boolean> { enabled ->
                window.setBackgroundDrawable(Glass.panel(this, enabled))
            }
            blurListener = listener
            windowManager.addCrossWindowBlurEnabledListener(listener)
        } else {
            window.setBackgroundDrawable(Glass.panel(this, false))
        }
    }

    private fun sizeWindow() {
        val m = resources.displayMetrics
        val width = min((m.widthPixels * 0.9f).toInt(), dp(440))
        window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        window.setGravity(Gravity.CENTER)
        scroll.maxHeight = (m.heightPixels * 0.5f).toInt()
    }

    // ---- input ----

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent) {
        if (intent.getBooleanExtra(EXTRA_FROM_CLIPBOARD, false)) {
            // Android only lets the focused app read the clipboard, so wait for focus.
            waitingForClipboard = true
            wordView.text = ""
            if (hasWindowFocus()) readClipboardAndLookup()
            return
        }
        val text = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)
            ?: intent.getCharSequenceExtra(Intent.EXTRA_TEXT)
            ?: intent.getStringExtra(EXTRA_QUERY)
        start(text)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && waitingForClipboard) readClipboardAndLookup()
    }

    private fun readClipboardAndLookup() {
        waitingForClipboard = false
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = clipboard.primaryClip
        val text = if (clip != null && clip.itemCount > 0) clip.getItemAt(0).coerceToText(this) else null
        start(text)
    }

    private fun start(raw: CharSequence?) {
        val query = Dictionary.cleanQuery(raw)
        if (query.isEmpty()) {
            Toast.makeText(this, R.string.clipboard_empty, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        lookup(query)
    }

    // ---- lookup: show the main result fast, then fill Hindi under each definition ----

    private fun lookup(query: String) {
        currentQuery = query
        job?.cancel()
        wordView.text = query
        phoneticView.visibility = View.GONE
        messageView.visibility = View.GONE
        hindiStatus.visibility = View.GONE
        contentView.removeAllViews()
        hindiSlots.clear()
        speakWordButton.setOnClickListener {
            if (Dictionary.isHindi(query)) speaker.speakHindi(query) else speaker.speakEnglish(query, null)
        }

        val cached = Dictionary.cached(query)
        job = lifecycleScope.launch {
            val r = if (cached != null) {
                cached
            } else {
                loadingView.visibility = View.VISIBLE
                val result = runCatching {
                    withContext(Dispatchers.IO) { Dictionary.lookup(query, translateDefinitions = false) }
                }
                ensureActive() // a newer lookup replaced this one
                loadingView.visibility = View.GONE
                result.getOrElse {
                    showMessage(getString(R.string.no_internet))
                    return@launch
                }
            }
            loadingView.visibility = View.GONE
            render(r)
            Dictionary.remember(r)

            if (hindiSlots.any { it.first.definitionHi == null }) {
                hindiStatus.text = getString(R.string.hindi_loading)
                hindiStatus.visibility = View.VISIBLE
                runCatching { withContext(Dispatchers.IO) { Dictionary.addHindiToDefinitions(r) } }
                ensureActive()
                hindiStatus.visibility = View.GONE
                fillHindiSlots()
            }
        }
    }

    private fun showMessage(text: String) {
        messageView.text = text
        messageView.visibility = View.VISIBLE
    }

    private fun render(r: LookupResult) {
        contentView.removeAllViews()
        hindiSlots.clear()
        wordView.text = r.query
        if (r.isHindiQuery) {
            speakWordButton.setOnClickListener { speaker.speakHindi(r.query) }
        } else {
            speakWordButton.setOnClickListener { speaker.speakEnglish(r.englishWord, r.audioUrl) }
        }
        if (!r.isHindiQuery && r.phonetic != null) {
            phoneticView.text = r.phonetic
            phoneticView.visibility = View.VISIBLE
        }

        if (r.isHindiQuery) renderEnglishBox(r) else renderHindiBox(r)

        if (r.englishGroups.isEmpty() && r.mainTranslation == null && r.translationGroups.isEmpty()) {
            showMessage(getString(R.string.nothing_found))
            return
        }

        if (r.englishGroups.isNotEmpty() && r.isHindiQuery) {
            contentView.addView(sectionTitle("${getString(R.string.english)}: ${r.englishWord}" +
                (r.phonetic?.let { "  $it" } ?: "")))
        }
        for (group in r.englishGroups) renderPosGroup(group)

        if (r.synonyms.isNotEmpty()) {
            contentView.addView(sectionTitle(getString(R.string.similar_words)))
            val chips = ChipGroup(this).apply { setPadding(0, dp(6), 0, 0) }
            for (syn in r.synonyms) chips.addView(glassChip(syn))
            contentView.addView(chips)
        }
    }

    /** English word → Hindi card: main meaning plus meanings by part of speech. */
    private fun renderHindiBox(r: LookupResult) {
        if (r.mainTranslation == null && r.translationGroups.isEmpty()) return
        val inner = glassCard(HINDI_TINT)
        inner.addView(cardHeader(getString(R.string.hindi)) {
            speaker.speakHindi(r.mainTranslation ?: r.translationGroups.first().words.first())
        })
        r.mainTranslation?.let { inner.addView(text(it, 22f, bold = true)) }
        for (g in r.translationGroups) {
            val label = Dictionary.hindiPos(g.pos)?.let { "$it (${g.pos})" } ?: g.pos
            val line = if (label.isBlank()) g.words.joinToString(", ")
            else "$label: ${g.words.joinToString(", ")}"
            inner.addView(text(line, 15f).apply { setPadding(0, dp(4), 0, 0) })
        }
    }

    /** Hindi word → English card: main English meaning plus alternatives by part of speech. */
    private fun renderEnglishBox(r: LookupResult) {
        if (r.mainTranslation == null && r.translationGroups.isEmpty()) return
        val inner = glassCard(ENGLISH_TINT)
        inner.addView(cardHeader(getString(R.string.english)) {
            speaker.speakEnglish(r.englishWord, r.audioUrl)
        })
        r.mainTranslation?.let { inner.addView(text(it, 22f, bold = true)) }
        for (g in r.translationGroups) {
            val line = if (g.pos.isBlank()) g.words.joinToString(", ")
            else "${g.pos}: ${g.words.joinToString(", ")}"
            inner.addView(text(line, 15f).apply { setPadding(0, dp(4), 0, 0) })
        }
    }

    private fun renderPosGroup(group: PosGroup) {
        val hindiPos = Dictionary.hindiPos(group.pos)
        contentView.addView(sectionTitle(group.pos + (hindiPos?.let { "  ·  $it" } ?: "")).apply {
            setTypeface(typeface, Typeface.BOLD_ITALIC)
        })
        val hindiColor = ContextCompat.getColor(this, R.color.hindi_text)
        val secondary = MaterialColors.getColor(contentView, android.R.attr.textColorSecondary)
        group.senses.forEachIndexed { i, sense ->
            contentView.addView(text("${i + 1}. ${sense.definition}", 16f).apply {
                setPadding(0, dp(8), 0, 0)
            })
            val defHi = text(sense.definitionHi ?: "", 15f).apply {
                setTextColor(hindiColor)
                setPadding(dp(18), dp(2), 0, 0)
                visibility = if (sense.definitionHi == null) View.GONE else View.VISIBLE
            }
            contentView.addView(defHi)
            val example = sense.example
            var exHi: TextView? = null
            if (example != null) {
                contentView.addView(text("“$example”", 15f).apply {
                    setTypeface(typeface, Typeface.ITALIC)
                    setTextColor(secondary)
                    setPadding(dp(18), dp(4), 0, 0)
                })
                val hiView = text(sense.exampleHi?.let { h -> "“$h”" } ?: "", 14f).apply {
                    setTextColor(hindiColor)
                    setPadding(dp(18), dp(2), 0, 0)
                    visibility = if (sense.exampleHi == null) View.GONE else View.VISIBLE
                }
                contentView.addView(hiView)
                exHi = hiView
            }
            hindiSlots.add(Triple(sense, defHi, exHi))
        }
    }

    private fun fillHindiSlots() {
        for ((sense, defView, exView) in hindiSlots) {
            sense.definitionHi?.let { defView.text = it; defView.visibility = View.VISIBLE }
            if (exView != null) sense.exampleHi?.let { exView.text = "“$it”"; exView.visibility = View.VISIBLE }
        }
    }

    // ---- small view helpers ----

    /** Adds a tinted glass card to the content and returns its inner column. */
    private fun glassCard(tint: Int): LinearLayout {
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Glass.card(this@LookupActivity, tint)
            setPadding(dp(16), dp(10), dp(10), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        contentView.addView(inner)
        return inner
    }

    private fun cardHeader(title: String, onSpeak: () -> Unit): View {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.addView(text(title, 13f, bold = true).apply {
            setTextColor(ContextCompat.getColor(this@LookupActivity, R.color.hindi_text))
            letterSpacing = 0.04f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(TextView(this).apply {
            text = "🔊"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            contentDescription = getString(R.string.speak)
            background = Glass.button(this@LookupActivity)
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
            setOnClickListener { onSpeak() }
        })
        return row
    }

    private fun glassChip(label: String): Chip = Chip(this).apply {
        text = label
        chipBackgroundColor = Glass.chipFill(this@LookupActivity)
        chipStrokeColor = Glass.chipStroke(this@LookupActivity)
        chipStrokeWidth = dp(1).toFloat()
        setEnsureMinTouchTargetSize(false)
        setOnClickListener { lookup(label) }
    }

    private fun sectionTitle(title: String): TextView =
        text(title, 16f, bold = true).apply { setPadding(0, dp(18), 0, 0) }

    private fun text(value: String, sizeSp: Float, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = value
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            setTextIsSelectable(true)
            setLineSpacing(0f, 1.1f)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun searchGoogle() {
        val q = if (Dictionary.isHindi(currentQuery)) "$currentQuery meaning" else "define $currentQuery"
        val uri = Uri.parse("https://www.google.com/search?q=" + Uri.encode(q))
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
        finish()
    }

    override fun onDestroy() {
        job?.cancel()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            blurListener?.let { windowManager.removeCrossWindowBlurEnabledListener(it) }
        }
        speaker.shutdown()
        super.onDestroy()
    }
}
