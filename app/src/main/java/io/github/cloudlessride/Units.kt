package io.github.cloudlessride

import android.content.Context
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Units for what is shown: distance and speed (km or miles) and heights (metres or feet),
 * set separately on the Display screen. Everything stored stays metric (ride files, history,
 * goals, backups, Health Connect), so switching changes only the screen, never the data.
 * Wheel size is always mm (a measured roll-out length).
 */
object Units {
    const val M_PER_MI = 1609.344
    const val M_PER_FT = 0.3048

    @Volatile var miles = false; private set
    @Volatile var feet = false; private set

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("display", 0)

    /** Read the choice; both start metric. Call where screens and the ride start. */
    fun load(ctx: Context) {
        val p = prefs(ctx)
        miles = p.getBoolean("miles", false); feet = p.getBoolean("feet", false)
    }
    /** Set the units without saving (the tests use it to check text in both systems). */
    fun use(miles: Boolean, feet: Boolean) { this.miles = miles; this.feet = feet }
    fun saveMiles(ctx: Context, on: Boolean) { prefs(ctx).edit().putBoolean("miles", on).apply(); miles = on }
    fun saveFeet(ctx: Context, on: Boolean) { prefs(ctx).edit().putBoolean("feet", on).apply(); feet = on }

    // Names
    val dist get() = if (miles) "mi" else "km"
    val DIST get() = if (miles) "MI" else "KM"
    val speed get() = if (miles) "mph" else "km/h"
    val SPEED get() = if (miles) "MPH" else "KM/H"
    val height get() = if (feet) "ft" else "m"
    val HEIGHT get() = if (feet) "FT" else "M"

    // Metric -> shown
    fun d(m: Double): Double = m / (if (miles) M_PER_MI else 1000.0)       // metres -> km or mi
    fun s(kmh: Double): Double = if (miles) kmh * 1000 / M_PER_MI else kmh   // km/h -> km/h or mph
    fun h(m: Double): Double = if (feet) m / M_PER_FT else m                 // metres -> m or ft

    // Ready-made text
    fun dist1(m: Double) = String.format(Locale.US, "%.1f %s", d(m), dist)          // "24.3 km"
    fun distKm1(km: Double) = dist1(km * 1000)
    fun speed1(kmh: Double) = String.format(Locale.US, "%.1f %s", s(kmh), speed)    // "20.1 km/h"
    fun height0(m: Double) = String.format(Locale.US, "%.0f %s", h(m), height)      // "210 m"
    /** Short distances (route, off-route): metres or feet below about 1 km / 0.1 mi. */
    fun near(m: Double): String = when {
        !miles && m < 1000 -> "${m.toInt()} m"
        miles && m < M_PER_MI / 10 -> "${(m / M_PER_FT).roundToInt()} ft"
        else -> dist1(m)
    }
    /** GPS accuracy: "±6 m" or "±20 ft". */
    fun accuracy(m: Float) = if (feet) "\u00B1${(m / M_PER_FT).roundToInt()} ft" else "\u00B1${m.toInt()} m"

    // Goal values: stored as whole km and whole metres; shown and stepped in the chosen units.
    fun kmToShown(km: Int): Int = if (miles) (km * 1000 / M_PER_MI).roundToInt() else km
    fun shownToKm(v: Int): Int = if (miles) (v * M_PER_MI / 1000).roundToInt() else v
    /** Heights in feet are shown to the nearest 10 ft, so stepping by 100 ft stays on round numbers. */
    fun mToShown(m: Int): Int = if (feet) ((m / M_PER_FT) / 10).roundToInt() * 10 else m
    fun shownToM(v: Int): Int = if (feet) (v * M_PER_FT).roundToInt() else v
    /** A whole-km value as text in the chosen unit: "30 km" or "19 mi". */
    fun kmText(km: Int) = "${kmToShown(km)} $dist"
    fun mText(m: Int) = "${mToShown(m)} $height"
}
