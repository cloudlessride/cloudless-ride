package com.example.ridecadence

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.widget.TextView

/** Health Connect requires apps to explain how they use health data. */
class PrivacyPolicyActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply {
            setPadding(48, 96, 48, 48)
            setBackgroundColor(Color.BLACK)
            setTextColor(Color.WHITE)
            textSize = 16f
            text = "Ride Cadence privacy\n\n" +
                "This app reads your bike cadence sensor, heart rate broadcast, GPS and barometer during a ride. " +
                "It writes cadence readings to Health Connect on this phone and saves each ride as a CSV file " +
                "in Downloads/RideCadence on this phone. It sends nothing to the internet and shares nothing unless you tap " +
                "\"Share last ride\"."
        })
    }
}
