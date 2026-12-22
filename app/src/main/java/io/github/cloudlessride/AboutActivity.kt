package io.github.cloudlessride

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.widget.LinearLayout

/** Name, version, license, where the code lives, and the debug log switch. */
class AboutActivity : Activity() {
    private val dp by lazy { resources.displayMetrics.density }
    private var logoAnim: android.graphics.drawable.AnimatedVectorDrawable? = null

    /** The rider levels out, rides on and settles back into the icon, once; tap to see it again.
     *  The animation and the picture come from art/cloudless-ride.svg (tools/make_graphics.py). */
    private fun logo(): android.view.View {
        val still = android.widget.ImageView(this).apply { setImageResource(R.drawable.about_icon) }
        val anim = getDrawable(R.drawable.about_anim) as android.graphics.drawable.AnimatedVectorDrawable
        logoAnim = anim
        val moving = android.widget.ImageView(this).apply { setImageDrawable(anim) }
        val frame = android.widget.FrameLayout(this).apply {
            addView(still); addView(moving)
            contentDescription = "Cloudless Ride: a rider climbing a slope. Tap to see it ride."
            isClickable = true
        }
        anim.registerAnimationCallback(object : android.graphics.drawable.Animatable2.AnimationCallback() {
            override fun onAnimationEnd(d: android.graphics.drawable.Drawable?) {
                if (anim.isRunning) return   // a restart ends the run before it: not the real end
                // End on the drawing itself (the animated legs end close to it, not on it)
                still.animate().alpha(1f).setDuration(250).start()
                moving.animate().alpha(0f).setDuration(250).start()
            }
        })
        fun play() {
            if (anim.isRunning) return       // a tap while it plays: let it finish
            if (!android.animation.ValueAnimator.areAnimatorsEnabled()) {   // animations turned off in Android's settings
                still.alpha = 1f; moving.alpha = 0f; return
            }
            still.animate().cancel(); moving.animate().cancel()
            still.alpha = 0f; moving.alpha = 1f
            anim.reset(); anim.start()
        }
        frame.setOnClickListener { play() }
        frame.post { play() }
        return frame
    }

    override fun onDestroy() {
        logoAnim?.apply { clearAnimationCallbacks(); stop() }
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val body = Ui.screen(this, "About")
        fun add(v: android.view.View, top: Int = 6) = body.addView(v, Ui.cardParams(this, top))
        body.addView(logo(), LinearLayout.LayoutParams((160 * dp).toInt(), (160 * dp).toInt()).apply {
            gravity = android.view.Gravity.CENTER_HORIZONTAL; topMargin = (4 * dp).toInt() })
        add(Ui.text(this, "Cloudless Ride", 24f, bold = true), 4)
        add(Ui.text(this, AppInfo.version(this), 14f, Ui.QUIET), 0)
        add(Ui.text(this, "A bike ride app for riding for fun and getting fitter step by step. It uses open Bluetooth " +
            "standards, so it works with any standard heart rate and speed/cadence sensor, works offline " +
            "and keeps your data on your phone.", 15f, Color.LTGRAY), 12)
        add(Ui.text(this, "Free software: you can use, study, share and change it under the GNU General Public License, " +
            "version 3 (GPL-3.0). It comes with no warranty.", 15f, Color.LTGRAY), 10)

        add(Ui.row(this, "Source code", "github.com/cloudlessride/cloudless-ride") { open(REPO) }, 16)
        add(Ui.row(this, "License text", "GPL-3.0") { open("$REPO/blob/main/LICENSE") }, 8)
        add(Ui.row(this, "Privacy", "What the app keeps, and where") {
            startActivity(Intent(this, PrivacyPolicyActivity::class.java))
        }, 8)
        add(Ui.text(this, "Made by zeevdor, with AI coding help.", 13f, Ui.QUIET), 12)

        // App setting: the debug log
        body.addView(Ui.section(this, "For troubleshooting"))
        val prefs = getSharedPreferences("app", 0)
        val card = Ui.card(this)
        card.addView(android.widget.Switch(this).apply {
            text = "Debug log"; textSize = 16f; setTextColor(Color.WHITE)
            minimumHeight = (48 * dp).toInt()
            isChecked = prefs.getBoolean("debug", false)
            setOnCheckedChangeListener { _, on ->
                prefs.edit().putBoolean("debug", on).apply()
                DebugLog.enabled = on
            }
        }, LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(Ui.text(this, "Saves a technical log with each ride. It includes your sensors' Bluetooth " +
            "addresses, so check it before sharing.", 13f, Ui.QUIET).apply { setPadding(0, (6 * dp).toInt(), 0, 0) })
        body.addView(card, Ui.cardParams(this, 4))
        body.addView(android.view.View(this), LinearLayout.LayoutParams(1, (24 * dp).toInt()))
    }

    /** Opens a link in the browser; a phone without one just gets a note instead of a crash. */
    private fun open(url: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        catch (_: android.content.ActivityNotFoundException) {
            android.widget.Toast.makeText(this, "No browser found. The address is $url", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    private companion object { const val REPO = "https://github.com/cloudlessride/cloudless-ride" }
}
