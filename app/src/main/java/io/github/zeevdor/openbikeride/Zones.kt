package io.github.zeevdor.openbikeride

import android.content.Context
import android.graphics.Color
import kotlin.math.roundToInt

/**
 * The rider's target ranges, set on the Rider settings screen. Numbers inside the range are
 * white, below it cool blue, above it amber, so you can tell at a glance without reading.
 * Loaded from storage at start; the defaults below were set for the first rider.
 */
object Zones {
    const val DEF_CADENCE_LOW = 80
    const val DEF_CADENCE_HIGH = 95
    const val DEF_HR_LOW = 115
    const val DEF_HR_HIGH = 130

    // Limits for what can be set
    val CADENCE_RANGE = 40..140
    val HR_RANGE = 60..210

    @Volatile var CADENCE_LOW = DEF_CADENCE_LOW; private set
    @Volatile var CADENCE_HIGH = DEF_CADENCE_HIGH; private set
    /**
     * Heart rate endurance zone (zone 2). Check it with the talk test: able to speak
     * in full sentences = in the zone.
     */
    @Volatile var HR_LOW = DEF_HR_LOW; private set
    @Volatile var HR_HIGH = DEF_HR_HIGH; private set

    val BLUE = Color.rgb(138, 180, 248)
    val AMBER = Color.rgb(255, 179, 0)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("rider", 0)

    /** Read the rider's zones; call from each screen and the ride service as they start. */
    fun load(ctx: Context) {
        val p = prefs(ctx)
        HR_LOW = p.getInt("hrLow", DEF_HR_LOW); HR_HIGH = p.getInt("hrHigh", DEF_HR_HIGH)
        CADENCE_LOW = p.getInt("cadLow", DEF_CADENCE_LOW); CADENCE_HIGH = p.getInt("cadHigh", DEF_CADENCE_HIGH)
    }

    fun saveHr(ctx: Context, low: Int, high: Int) {
        prefs(ctx).edit().putInt("hrLow", low).putInt("hrHigh", high).apply()
        HR_LOW = low; HR_HIGH = high
    }

    fun saveCadence(ctx: Context, low: Int, high: Int) {
        prefs(ctx).edit().putInt("cadLow", low).putInt("cadHigh", high).apply()
        CADENCE_LOW = low; CADENCE_HIGH = high
    }

    /**
     * Suggested easy-endurance heart rate range from age and resting heart rate:
     * maximum from the Tanaka formula (208 - 0.7 x age), then 60 to 70% of the heart rate
     * reserve above resting (Karvonen). An estimate: real maximums vary a lot between people.
     * Returns (low, high, estimated max), or null if the numbers don't make sense.
     */
    fun suggestHr(age: Int, resting: Int): Triple<Int, Int, Int>? {
        if (age !in 10..100 || resting !in 30..110) return null
        val max = 208 - 0.7 * age
        if (max - resting < 30) return null
        val reserve = max - resting
        return Triple((resting + 0.6 * reserve).roundToInt(), (resting + 0.7 * reserve).roundToInt(), max.roundToInt())
    }

    fun color(value: Int?, low: Int, high: Int): Int = when {
        value == null || value == 0 || high == 0 -> Color.WHITE
        value < low -> BLUE
        value > high -> AMBER
        else -> Color.WHITE
    }
}
