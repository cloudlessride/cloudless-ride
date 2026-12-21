package io.github.zeevdor.openbikeride

import android.content.Context
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * An optional long-ride goal and a gentle build-up toward it: each week, one long easy ride
 * a little longer than your longest recent ride, and every 4th week an easier one.
 *
 * It builds on what you actually rode, so a missed week or a short ride simply means the
 * target waits. The pace is the rider's choice; age alone predicts recovery too poorly
 * to set it. A rough guide, not medical or coaching advice.
 */
object Plan {
    enum class Pace(val label: String, val step: Double) {
        GENTLE("Gentle, +5% a week", 0.05),
        STEADY("Steady, +10% a week", 0.10),
        FASTER("Faster, +15% a week", 0.15)
    }

    /** goalKm null = no long-ride goal: just record rides and look at totals. */
    data class Settings(val goalKm: Int?, val pace: Pace)

    val GOAL_CHOICES = listOf(20, 30, 40, 50, 60, 65, 70, 80, 100, 120, 150, 200)
    /** The same choices in miles (stored as whole km, like every distance). */
    val GOAL_CHOICES_MI = listOf(10, 15, 20, 25, 30, 35, 40, 50, 60, 75, 100, 125)
    /** Goal choices in the chosen unit, as stored km. */
    fun goalChoicesKm(): List<Int> = if (Units.miles) GOAL_CHOICES_MI.map { Units.shownToKm(it) } else GOAL_CHOICES
    private const val DEFAULT_GOAL = 65
    private const val DAY_MS = 24 * 3600 * 1000L
    /** Easy week: long ride at about this share of your recent longest. */
    private const val EASY_SHARE = 0.75

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("plan", 0)

    fun settings(ctx: Context): Settings {
        val p = prefs(ctx)
        val goal = p.getInt("goalKm", DEFAULT_GOAL)
        val pace = Pace.values().firstOrNull { it.name == p.getString("pace", null) } ?: Pace.STEADY
        return Settings(goal.takeIf { it > 0 }, pace)
    }

    fun save(ctx: Context, s: Settings) =
        prefs(ctx).edit().putInt("goalKm", s.goalKm ?: 0).putString("pace", s.pace.name).apply()

    /** Longest ride of the last 14 days, in km. */
    fun recentLongestKm(rides: List<RideStats>, nowMs: Long): Double =
        rides.filter { nowMs - it.startMs < 14 * DAY_MS }.maxOfOrNull { it.distanceM / 1000 } ?: 0.0

    private fun weekOf(ms: Long): LocalDate =
        Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()
            .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    /** Weeks since the week of the first recorded ride (0 = that week). */
    private fun weekIndex(rides: List<RideStats>, nowMs: Long): Long {
        val first = rides.minOfOrNull { it.startMs } ?: return 0
        return ChronoUnit.WEEKS.between(weekOf(first), weekOf(nowMs))
    }

    /** Every 4th week is easier: three weeks up, one week down. */
    private fun easy(index: Long) = index % 4 == 3L

    data class Next(val km: Int, val easyWeek: Boolean, val reached: Boolean)

    /** This week's long ride, or null without a goal. */
    fun next(rides: List<RideStats>, nowMs: Long, s: Settings): Next? {
        val goal = s.goalKm ?: return null
        val floor = min(20, goal)
        val longest = recentLongestKm(rides, nowMs)
        if (longest >= goal) return Next(goal, easyWeek = false, reached = true)
        if (longest < 1) {
            // Nothing recent: restart from 80% of the longest ever, or 20 km.
            val ever = rides.maxOfOrNull { it.distanceM / 1000 } ?: 0.0
            return Next(min(goal, max(floor, (ever * 0.8).roundToInt())), easyWeek = false, reached = false)
        }
        val easyWeek = easy(weekIndex(rides, nowMs))
        if (easyWeek) {
            // Shorter than your recent longest; the usual 20 km floor would make it longer.
            val km = max(longest * EASY_SHARE, min(10.0, longest))
            return Next(min(goal, max(1, km.roundToInt())), easyWeek = true, reached = false)
        }
        return Next(min(goal, max(floor, (longest * (1 + s.pace.step)).roundToInt())), easyWeek = false, reached = false)
    }

    /** Rough weeks left, counting this week's long ride and the easy weeks. Null without a goal. */
    fun weeksToGoal(rides: List<RideStats>, nowMs: Long, s: Settings): Int? {
        val goal = s.goalKm ?: return null
        val n = next(rides, nowMs, s) ?: return null
        if (n.reached) return 0
        // An easy week doesn't step up: count on from the recent longest (with the usual floor).
        var km = if (n.easyWeek) max(min(20, goal).toDouble(), recentLongestKm(rides, nowMs)) else n.km.toDouble()
        var index = weekIndex(rides, nowMs)
        var weeks = 1
        while (km < goal && weeks < 104) {
            index++; weeks++
            if (!easy(index)) km *= 1 + s.pace.step
        }
        return weeks
    }

    /** One line for the ride summary, or null without a goal. */
    fun summaryLine(ctx: Context, rides: List<RideStats>, nowMs: Long): String? {
        val s = settings(ctx)
        val n = next(rides, nowMs, s) ?: return null
        return when {
            n.reached -> "Long-ride goal ${Units.kmText(s.goalKm!!)} reached. Keep riding it comfortably."
            n.easyWeek -> "Next long ride: ${Units.kmText(n.km)}, an easy week (goal ${Units.kmText(s.goalKm!!)})"
            else -> "Next long ride: ${Units.kmText(n.km)} (goal ${Units.kmText(s.goalKm!!)})"
        }
    }
}
