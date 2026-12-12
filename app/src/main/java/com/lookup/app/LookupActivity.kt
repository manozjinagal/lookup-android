package com.lookup.app

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The "Look Up" sheet. Opened from the text-selection menu (PROCESS_TEXT),
 * from Share, from the Quick Settings tile (reads the clipboard) or from the app's own search box.
 */
class LookupActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_QUERY = "com.lookup.app.QUERY"
        const val EXTRA_FROM_CLIPBOARD = "com.lookup.app.FROM_CLIPBOARD"
    }

    private lateinit var speaker: Speaker
    private var dialog: BottomSheetDialog? = null
    private var job: Job? = null
    private var waitingForClipboard = false

    private lateinit var wordView: TextView
    private lateinit var phoneticView: TextView
    private lateinit var loadingView: View
    private lateinit var messageView: TextView
    private lateinit var contentView: LinearLayout
    private lateinit var speakWordButton: MaterialButton

    private var currentQuery = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        speaker = Speaker(this)
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent) {
        if (intent.getBooleanExtra(EXTRA_FROM_CLIPBOARD, false)) {
            // Android only lets the focused app read the clipboard, so wait for focus.
            waitingForClipboard = true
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
        showSheet()
        lookup(query)
    }

    private fun showSheet() {
        if (dialog != null) return
        val sheet = BottomSheetDialog(this)
        val root = layoutInflater.inflate(R.layout.sheet_lookup, null)
        sheet.setContentView(root)
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sheet.behavior.skipCollapsed = true
        sheet.setOnDismissListener { finish() }

        wordView = root.findViewById(R.id.word)
        phoneticView = root.findViewById(R.id.phonetic)
        loadingView = root.findViewById(R.id.loading)
        messageView = root.findViewById(R.id.message)
        contentView = root.findViewById(R.id.content)
        speakWordButton = root.findViewById(R.id.speak_word)
        root.findViewById<View>(R.id.close).setOnClickListener { sheet.dismiss() }
        root.findViewById<View>(R.id.search_google).setOnClickListener { searchGoogle() }

        dialog = sheet
        sheet.show()
    }

    private fun lookup(query: String) {
        currentQuery = query
        job?.cancel()
        wordView.text = query
        phoneticView.visibility = View.GONE
        messageView.visibility = View.GONE
        contentView.removeAllViews()
        loadingView.visibility = View.VISIBLE
        speakWordButton.setOnClickListener {
            if (Dictionary.isHindi(query)) speaker.speakHindi(query) else speaker.speakEnglish(query, null)
        }

        job = lifecycleScope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { Dictionary.lookup(query) } }
            ensureActive() // a newer lookup replaced this one
            loadingView.visibility = View.GONE
            result.onSuccess { render(it) }.onFailure {
                showMessage(getString(R.string.no_internet))
            }
        }
    }

    private fun showMessage(text: String) {
        messageView.text = text
        messageView.visibility = View.VISIBLE
    }

    private fun render(r: LookupResult) {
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
            val chips = ChipGroup(this)
            for (syn in r.synonyms) {
                chips.addView(Chip(this).apply {
                    text = syn
                    setOnClickListener { lookup(syn) }
                })
            }
            contentView.addView(chips)
        }
    }

    /** English word → Hindi box: main meaning plus meanings by part of speech. */
    private fun renderHindiBox(r: LookupResult) {
        if (r.mainTranslation == null && r.translationGroups.isEmpty()) return
        val box = boxCard()
        val inner = box.getChildAt(0) as LinearLayout
        inner.addView(boxHeader(getString(R.string.hindi)) {
            speaker.speakHindi(r.mainTranslation ?: r.translationGroups.first().words.first())
        })
        r.mainTranslation?.let { inner.addView(text(it, 22f, bold = true)) }
        for (g in r.translationGroups) {
            val label = Dictionary.hindiPos(g.pos)?.let { "$it (${g.pos})" } ?: g.pos
            val line = if (label.isBlank()) g.words.joinToString(", ")
            else "$label: ${g.words.joinToString(", ")}"
            inner.addView(text(line, 15f).apply { setPadding(0, dp(4), 0, 0) })
        }
        contentView.addView(box)
    }

    /** Hindi word → English box: main English meaning plus alternatives by part of speech. */
    private fun renderEnglishBox(r: LookupResult) {
        if (r.mainTranslation == null && r.translationGroups.isEmpty()) return
        val box = boxCard()
        val inner = box.getChildAt(0) as LinearLayout
        inner.addView(boxHeader(getString(R.string.english)) {
            speaker.speakEnglish(r.englishWord, r.audioUrl)
        })
        r.mainTranslation?.let { inner.addView(text(it, 22f, bold = true)) }
        for (g in r.translationGroups) {
            val line = if (g.pos.isBlank()) g.words.joinToString(", ")
            else "${g.pos}: ${g.words.joinToString(", ")}"
            inner.addView(text(line, 15f).apply { setPadding(0, dp(4), 0, 0) })
        }
        contentView.addView(box)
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
            sense.definitionHi?.let {
                contentView.addView(text(it, 15f).apply {
                    setTextColor(hindiColor)
                    setPadding(dp(18), dp(2), 0, 0)
                })
            }
            sense.example?.let {
                contentView.addView(text("“$it”", 15f).apply {
                    setTypeface(typeface, Typeface.ITALIC)
                    setTextColor(secondary)
                    setPadding(dp(18), dp(4), 0, 0)
                })
            }
            sense.exampleHi?.let {
                contentView.addView(text("“$it”", 14f).apply {
                    setTextColor(hindiColor)
                    setPadding(dp(18), dp(2), 0, 0)
                })
            }
        }
    }

    // ---- small view helpers ----

    private fun boxCard(): MaterialCardView {
        val card = MaterialCardView(this)
        card.setCardBackgroundColor(ContextCompat.getColor(this, R.color.hindi_box))
        card.radius = dp(16).toFloat()
        card.strokeWidth = 0
        card.cardElevation = 0f
        card.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) }
        val inner = LinearLayout(this)
        inner.orientation = LinearLayout.VERTICAL
        inner.setPadding(dp(16), dp(12), dp(16), dp(16))
        card.addView(inner)
        return card
    }

    private fun boxHeader(title: String, onSpeak: () -> Unit): View {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = android.view.Gravity.CENTER_VERTICAL
        row.addView(text(title, 14f, bold = true).apply {
            setTextColor(ContextCompat.getColor(this@LookupActivity, R.color.on_hindi_box))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialIconButtonStyle).apply {
            text = "🔊"
            contentDescription = getString(R.string.speak)
            setOnClickListener { onSpeak() }
        })
        return row
    }

    private fun sectionTitle(title: String): TextView =
        text(title, 17f, bold = true).apply { setPadding(0, dp(20), 0, 0) }

    private fun text(value: String, sizeSp: Float, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = value
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            setTextIsSelectable(true)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun searchGoogle() {
        val q = if (Dictionary.isHindi(currentQuery)) "$currentQuery meaning" else "define $currentQuery"
        val uri = Uri.parse("https://www.google.com/search?q=" + Uri.encode(q))
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
        dialog?.dismiss()
    }

    override fun onDestroy() {
        job?.cancel()
        dialog?.setOnDismissListener(null)
        dialog?.dismiss()
        speaker.shutdown()
        super.onDestroy()
    }
}
