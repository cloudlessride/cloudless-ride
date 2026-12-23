package io.github.cloudlessride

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
        val body = Ui.screen(this, "Privacy")
        fun text(s: String, size: Float, color: Int = Color.WHITE, bold: Boolean = false) = TextView(this).apply {
            text = s; textSize = size; setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, (6 * dp).toInt(), 0, (6 * dp).toInt())
            body.addView(this)
        }
        text("During a ride, this app reads your heart rate and speed/cadence sensors over Bluetooth, " +
            "and the phone's GPS and barometer.", 15f, Color.LTGRAY)
        text("It writes cadence readings to Health Connect on this phone, and saves each ride as a CSV file " +
            "in Downloads/CloudlessRide on this phone. Ride files include your GPS positions. Files in Downloads can be " +
            "seen in the Files app, from a computer over USB, and by other apps you have allowed to access all files.", 15f, Color.LTGRAY)
        text("Only if you turn it on in Rider settings, it reads your resting heart rate from Health Connect (the last " +
            "30 days, written by Fit, Google Health or another app) to keep your heart rate zone current and to note a high " +
            "reading before a ride. It keeps nothing of it: it reads when needed, on this phone only. The year of birth " +
            "you can add there, for the zone suggestion, stays on this phone and in your backups.", 15f, Color.LTGRAY)
        text("How a ride felt, if you note it after the ride, is saved on this phone, in your backups and in exported " +
            "tables. Your answers to the heart rate insight go in a log on this phone that is never sent anywhere, and " +
            "leaves the phone only if you export it from About.", 15f, Color.LTGRAY)
        text("It has no internet access: it sends nothing anywhere. A ride or your rides leave the phone only when " +
            "you choose: \"Share this ride\" on a ride in Progress, or \"Export\" in Progress, and then where it goes.", 15f, Color.LTGRAY)
    }
}
