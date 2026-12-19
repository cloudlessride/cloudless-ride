package io.github.zeevdor.openbikeride

import android.graphics.Color

/**
 * Target ranges. Numbers inside the range are white, below it cool blue, above it amber,
 * so you can tell at a glance without reading. Change the values to your own.
 * A range of 0..0 turns the colouring off.
 */
object Zones {
    const val CADENCE_LOW = 80
    const val CADENCE_HIGH = 95

    // Heart rate endurance zone (zone 2). Work yours out from resting and maximum heart rate
    // (heart rate reserve method, 60 to 70%) and check it with the talk test: able to speak
    // in full sentences = in the zone. 0..0 turns the colouring off.
    const val HR_LOW = 115
    const val HR_HIGH = 130

    val BLUE = Color.rgb(138, 180, 248)
    val AMBER = Color.rgb(255, 179, 0)

    fun color(value: Int?, low: Int, high: Int): Int = when {
        value == null || value == 0 || high == 0 -> Color.WHITE
        value < low -> BLUE
        value > high -> AMBER
        else -> Color.WHITE
    }
}
