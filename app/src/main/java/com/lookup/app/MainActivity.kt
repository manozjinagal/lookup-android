package com.lookup.app

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.provider.Settings
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.util.TypedValue
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val query = findViewById<EditText>(R.id.query)
        val go = {
            val text = query.text.toString()
            if (text.isNotBlank()) {
                startActivity(
                    Intent(this, LookupActivity::class.java).putExtra(LookupActivity.EXTRA_QUERY, text)
                )
            }
        }
        findViewById<View>(R.id.go).setOnClickListener { go() }
        query.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) { go(); true } else false
        }

        showSteps()

        findViewById<View>(R.id.tap_section).visibility = if (TapMode.AVAILABLE) View.VISIBLE else View.GONE
        findViewById<View>(R.id.tap_turn_on).setOnClickListener {
            runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        findViewById<View>(R.id.app_info).setOnClickListener {
            runCatching {
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                )
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val addTile = findViewById<View>(R.id.add_tile)
            addTile.visibility = View.VISIBLE
            addTile.setOnClickListener {
                val sbm = getSystemService(StatusBarManager::class.java)
                sbm.requestAddTileService(
                    ComponentName(this, LookupTileService::class.java),
                    getString(R.string.look_up),
                    Icon.createWithResource(this, R.drawable.ic_tile),
                    mainExecutor,
                ) { }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!TapMode.AVAILABLE) return
        val on = TapMode.isOn()
        findViewById<TextView>(R.id.tap_body).text =
            getString(if (on) R.string.tap_on else R.string.tap_body)
        findViewById<View>(R.id.tap_buttons).visibility = if (on) View.GONE else View.VISIBLE
    }

    /** The three steps, each with its number set in the serif, in indigo. */
    private fun showSteps() {
        val list = findViewById<LinearLayout>(R.id.steps)
        val neel = ContextCompat.getColor(this, R.color.neel)
        val ink = ContextCompat.getColor(this, R.color.ink)
        val serif = ResourcesCompat.getFont(this, R.font.tiro)
        resources.getStringArray(R.array.how_to_steps).forEachIndexed { i, step ->
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.setPadding(0, dp(8), 0, 0)
            row.addView(TextView(this).apply {
                text = (i + 1).toString()
                typeface = serif
                setTextColor(neel)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                includeFontPadding = false
                minWidth = dp(26)
            })
            row.addView(TextView(this).apply {
                text = step
                setTextColor(ink)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setLineSpacing(0f, 1.3f)
            })
            list.addView(row)
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
