package io.github.zeevdor.openbikeride

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** How the app uses your data. Also opened by Health Connect from its permission screens. */
class PrivacyPolicyActivity : Activity() {
    private val dp by lazy { resources.displayMetrics.density }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(body)
            // Keep clear of the status and navigation bars (Android 15+ draws edge to edge).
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
        text("Open Bike Ride privacy", 22f, bold = true)
        text("During a ride, this app reads your heart rate and speed/cadence sensors over Bluetooth, " +
            "and the phone's GPS and barometer.", 15f, Color.LTGRAY)
        text("It writes cadence readings to Health Connect on this phone, and saves each ride as a CSV file " +
            "in Downloads/OpenBikeRide on this phone. Ride files include your GPS positions.", 15f, Color.LTGRAY)
        text("It has no internet access: it sends nothing anywhere, and shares a ride only when you tap " +
            "\"Share last ride\" and choose where it goes.", 15f, Color.LTGRAY)
    }
}
