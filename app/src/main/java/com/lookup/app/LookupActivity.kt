package com.lookup.app

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDialog
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.function.Consumer

/**
 * The "Look Up" popup. Opened from the text-selection menu (PROCESS_TEXT),
 * from Share, from the Quick Settings tile (reads the clipboard) or from the app's own search box.
 */
class LookupActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_QUERY = "com.lookup.app.QUERY"
        const val EXTRA_FROM_CLIPBOARD = "com.lookup.app.FROM_CLIPBOARD"
    }

    private lateinit var speaker: Speaker
    private var dialog: AppCompatDialog? = null
    private var job: Job? = null
    private var waitingForClipboard = false

    private lateinit var wordView: TextView
    private lateinit var phoneticView: TextView
    private lateinit var loadingView: View
    private lateinit var messageView: TextView
    private lateinit var contentView: LinearLayout
    private lateinit var speakWordButton: MaterialButton
    private lateinit var bodyScroll: NestedScrollView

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
        val sheet = AppCompatDialog(this, R.style.Theme_LookUp_Popup)
        val root = layoutInflater.inflate(R.layout.sheet_lookup, null) as MaxHeightLinearLayout
        // Never taller than about two thirds of the screen; longer entries scroll inside.
        root.maxHeight = (resources.displayMetrics.heightPixels * 0.68f).toInt()
        sheet.setContentView(root)
        sheet.setCanceledOnTouchOutside(true)
        sheet.setOnDismissListener { finish() }

        wordView = root.findViewById(R.id.word)
        phoneticView = root.findViewById(R.id.phonetic)
        loadingView = root.findViewById(R.id.loading)
        messageView = root.findViewById(R.id.message)
        contentView = root.findViewById(R.id.content)
        speakWordButton = root.findViewById(R.id.speak_word)
        bodyScroll = root.findViewById(R.id.body_scroll)
        root.findViewById<View>(R.id.close).setOnClickListener { sheet.dismiss() }
        root.findViewById<View>(R.id.search_google).setOnClickListener { searchGoogle() }

        dialog = sheet
        sheet.show()
        // A card floating in the middle, with a margin on each side (wider screens get a fixed width).
        val width = minOf(resources.displayMetrics.widthPixels - dp(32), dp(480))
        sheet.window?.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        sheet.window?.setGravity(Gravity.CENTER)
        makeGlass(sheet)
    }

    private var blurListener: Consumer<Boolean>? = null

    /**
     * Liquid glass, like the Look Up popover on a Mac: on Android 12+ only the area under
     * the card is blurred and the card is see-through, so the app stays visible around it
     * and shows through it softly. When the phone can't blur (older Android, battery saver,
     * some devices) the card is nearly opaque so the text stays readable.
     */
    private fun makeGlass(sheet: AppCompatDialog) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val window = sheet.window ?: return
        val listener = Consumer<Boolean> { canBlur ->
            window.setBackgroundDrawableResource(if (canBlur) R.drawable.glass_sheet else R.drawable.glass_sheet_solid)
            window.setBackgroundBlurRadius(if (canBlur) dp(36) else 0)
        }
        blurListener = listener
        windowManager.addCrossWindowBlurEnabledListener(listener) // also reports the current state
    }

    private fun lookup(query: String) {
        currentQuery = query
        job?.cancel()
        wordView.text = query
        phoneticView.visibility = View.GONE
        messageView.visibility = View.GONE
        contentView.removeAllViews()
        bodyScroll.scrollTo(0, 0)
        loadingView.visibility = View.VISIBLE
        speakWordButton.setOnClickListener {
            if (Dictionary.isHindi(query)) speaker.speakHindi(query) else speaker.speakEnglish(query, null)
        }

        // Show the English meanings and the word's translation first (or a cached result at once),
        // then redraw when the Hindi version of every definition arrives.
        val cached = Dictionary.cached(query)
        job = lifecycleScope.launch {
            val r = cached ?: run {
                val result = runCatching {
                    withContext(Dispatchers.IO) { Dictionary.lookup(query, translateDefinitions = false) }
                }
                ensureActive() // a newer lookup replaced this one
                result.getOrElse {
                    loadingView.visibility = View.GONE
                    showMessage(getString(R.string.no_internet))
                    return@launch
                }
            }
            loadingView.visibility = View.GONE
            render(r)
            Dictionary.remember(r)

            val pending = r.englishGroups.any { g -> g.senses.any { it.definitionHi == null } }
            if (pending) {
                val added = runCatching {
                    withContext(Dispatchers.IO) { Dictionary.addHindiToDefinitions(r) }
                }.getOrDefault(false)
                ensureActive()
                if (added) {
                    messageView.visibility = View.GONE
                    contentView.removeAllViews()
                    render(r)
                }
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

        renderTranslation(r)

        if (r.englishGroups.isEmpty() && r.mainTranslation == null && r.translationGroups.isEmpty()) {
            showMessage(getString(R.string.nothing_found))
            return
        }

        if (r.englishGroups.isNotEmpty() && r.isHindiQuery) {
            contentView.addView(headingRow(serif(r.englishWord, 26f)))
            r.phonetic?.let { contentView.addView(sans(it, 16f, faded)) }
        }
        for (group in r.englishGroups) renderPosGroup(group)

        if (r.synonyms.isNotEmpty()) {
            contentView.addView(headingRow(sans(getString(R.string.similar_words), 14f, faded)))
            val chips = ChipGroup(this).apply { setPadding(0, dp(4), 0, 0) }
            for (syn in r.synonyms) chips.addView(wordChip(syn))
            contentView.addView(chips)
        }
    }

    /**
     * The other language, right under the headword: the main meaning large in indigo,
     * then the alternatives by part of speech. Hindi for an English word, English for a Hindi one.
     */
    private fun renderTranslation(r: LookupResult) {
        if (r.mainTranslation == null && r.translationGroups.isEmpty()) return
        val main = r.mainTranslation ?: r.translationGroups.first().words.first()
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(0, dp(12), 0, 0)
        row.addView(serif(main, 30f, neel).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(speakButton(if (r.isHindiQuery) getString(R.string.english) else getString(R.string.hindi)) {
            if (r.isHindiQuery) speaker.speakEnglish(r.englishWord, r.audioUrl) else speaker.speakHindi(main)
        })
        contentView.addView(row)

        for (g in r.translationGroups) {
            val line = SpannableStringBuilder()
            if (g.pos.isNotBlank()) {
                val label = if (r.isHindiQuery) g.pos else Dictionary.hindiPos(g.pos)?.let { "${g.pos} $it" } ?: g.pos
                line.append(label, StyleSpan(Typeface.ITALIC), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                line.setSpan(ForegroundColorSpan(faded), 0, line.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                line.append("  ")
            }
            line.append(g.words.joinToString(", "))
            contentView.addView(serif("", 17f).apply {
                text = line
                setPadding(0, dp(4), 0, 0)
            })
        }
    }

    /** One part of speech: an italic heading like a printed dictionary, then numbered senses. */
    private fun renderPosGroup(group: PosGroup) {
        val heading = group.pos + (Dictionary.hindiPos(group.pos)?.let { "   $it" } ?: "")
        contentView.addView(headingRow(serif(heading, 18f, faded).apply {
            setTypeface(typeface, Typeface.ITALIC)
        }))
        group.senses.forEachIndexed { i, sense ->
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.setPadding(0, dp(10), 0, 0)
            row.addView(sans((i + 1).toString(), 14f, neel).apply {
                setTypeface(typeface, Typeface.BOLD)
                minWidth = dp(22)
                setPadding(0, dp(3), 0, 0)
            })
            val body = LinearLayout(this)
            body.orientation = LinearLayout.VERTICAL
            body.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            body.addView(serif(sense.definition, 17f))
            sense.definitionHi?.let { body.addView(serif(it, 16f, neel).apply { setPadding(0, dp(2), 0, 0) }) }
            sense.example?.let {
                body.addView(serif("“$it”", 16f, faded).apply {
                    setTypeface(typeface, Typeface.ITALIC)
                    setPadding(0, dp(4), 0, 0)
                })
            }
            sense.exampleHi?.let { body.addView(serif("“$it”", 15f, faded).apply { setPadding(0, dp(2), 0, 0) }) }
            row.addView(body)
            contentView.addView(row)
        }
    }

    // ---- small view helpers ----

    private val serifFace by lazy { ResourcesCompat.getFont(this, R.font.tiro) }
    private val ink by lazy { ContextCompat.getColor(this, R.color.ink) }
    private val neel by lazy { ContextCompat.getColor(this, R.color.neel) }
    private val faded by lazy { ContextCompat.getColor(this, R.color.faded) }

    /** Words in either language: the bilingual serif, with a little extra leading. */
    private fun serif(value: String, sizeSp: Float, color: Int = ink): TextView =
        TextView(this).apply {
            text = value
            typeface = serifFace
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            setLineSpacing(0f, 1.25f)
            setTextIsSelectable(true)
        }

    /** Interface text: numbers, labels and the like, in the system sans. */
    private fun sans(value: String, sizeSp: Float, color: Int): TextView =
        TextView(this).apply {
            text = value
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        }

    /** A section heading followed by a hairline that runs to the edge of the card. */
    private fun headingRow(label: TextView): View {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(20) }
        row.addView(label)
        row.addView(View(this).apply {
            setBackgroundColor(ContextCompat.getColor(this@LookupActivity, R.color.rule))
            layoutParams = LinearLayout.LayoutParams(0, dp(1), 1f).apply { marginStart = dp(12) }
        })
        return row
    }

    private fun speakButton(language: String, onSpeak: () -> Unit): MaterialButton =
        MaterialButton(this, null, com.google.android.material.R.attr.materialIconButtonStyle).apply {
            setIconResource(R.drawable.ic_speak)
            iconTint = ColorStateList.valueOf(neel)
            contentDescription = "${getString(R.string.speak)}: $language"
            setOnClickListener { onSpeak() }
        }

    private fun wordChip(word: String): Chip = Chip(this).apply {
        text = word
        typeface = serifFace
        setTextColor(ink)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        chipBackgroundColor = ColorStateList.valueOf(Color.TRANSPARENT)
        chipStrokeColor = ColorStateList.valueOf(ContextCompat.getColor(this@LookupActivity, R.color.rule))
        chipStrokeWidth = dp(1).toFloat()
        shapeAppearanceModel = shapeAppearanceModel.withCornerSize(dp(8).toFloat())
        setOnClickListener { lookup(word) }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun searchGoogle() {
        val q = if (Dictionary.isHindi(currentQuery)) "$currentQuery meaning" else "define $currentQuery"
        val uri = Uri.parse("https://www.google.com/search?q=" + Uri.encode(q))
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
        dialog?.dismiss()
    }

    override fun onDestroy() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            blurListener?.let { windowManager.removeCrossWindowBlurEnabledListener(it) }
        }
        job?.cancel()
        dialog?.setOnDismissListener(null)
        dialog?.dismiss()
        speaker.shutdown()
        super.onDestroy()
    }
}
