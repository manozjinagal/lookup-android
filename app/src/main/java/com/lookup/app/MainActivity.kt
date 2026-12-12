package com.lookup.app

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.appcompat.app.AppCompatActivity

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
}
