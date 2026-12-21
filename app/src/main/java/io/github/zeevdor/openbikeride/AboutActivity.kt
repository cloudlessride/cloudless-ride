package io.github.zeevdor.openbikeride

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Name, version, license and where the code lives. */
class AboutActivity : Activity() {
    private val dp by lazy { resources.displayMetrics.density }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(body)
            setOnApplyWindowInsetsListener { v, insets ->
                val b = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding((16 * dp).toInt(), b.top + (10 * dp).toInt(), (16 * dp).toInt(), b.bottom + (10 * dp).toInt())
                insets
            }
        })
        fun text(s: String, size: Float, color: Int = Color.WHITE, bold: Boolean = false) = TextView(this).apply {
            text = s; textSize = size; setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, (6 * dp).toInt(), 0, (6 * dp).toInt())
            body.addView(this)
        }
        text("\u2190 Back", 17f, Color.LTGRAY).setOnClickListener { finish() }
        text("Open Bike Ride", 24f, bold = true)
        text(AppInfo.version(this), 14f, Color.GRAY)
        text("A bike ride app for riding for fun and getting fitter step by step. It uses open Bluetooth " +
            "standards, so it works with any standard heart rate and speed/cadence sensor, works offline " +
            "and keeps your data on your phone.", 15f, Color.LTGRAY)
        text("Free software: you can use, study, share and change it under the GNU General Public License, " +
            "version 3 (GPL-3.0). It comes with no warranty.", 15f, Color.LTGRAY)
        text("Source code: github.com/zeevdor/open-bike-ride", 15f, Zones.BLUE).setOnClickListener { open(REPO) }
        text("License text", 15f, Zones.BLUE).setOnClickListener { open("$REPO/blob/main/LICENSE") }
        text("Privacy", 15f, Zones.BLUE).setOnClickListener {
            startActivity(Intent(this, PrivacyPolicyActivity::class.java))
        }
        text("Made by zeevdor, with AI coding help.", 13f, Color.GRAY)

        // App setting: the debug log
        text("FOR TROUBLESHOOTING", 13f, Color.GRAY, bold = true).setPadding(0, (22 * dp).toInt(), 0, 0)
        val prefs = getSharedPreferences("app", 0)
        fun label() = if (prefs.getBoolean("debug", false)) "Debug log: on" else "Debug log: off"
        body.addView(android.widget.Button(this).apply {
            text = label(); isAllCaps = false
            setOnClickListener {
                val on = !prefs.getBoolean("debug", false)
                prefs.edit().putBoolean("debug", on).apply()
                DebugLog.enabled = on
                text = label()
            }
        })
        text("When on, each ride also saves a technical log next to its ride file, and the ride screen shows " +
            "sensor details. The log includes your sensors' Bluetooth addresses, so check it before sharing.", 13f, Color.GRAY)
    }

    /** Opens a link in the browser; a phone without one just gets a note instead of a crash. */
    private fun open(url: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        catch (_: android.content.ActivityNotFoundException) {
            android.widget.Toast.makeText(this, "No browser found. The address is $url", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    private companion object { const val REPO = "https://github.com/zeevdor/open-bike-ride" }
}
