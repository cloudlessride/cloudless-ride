package io.github.zeevdor.openbikeride

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The gradual build-up toward 60 to 70 km: each week, one long easy ride about
 * 10% longer than your longest recent ride. Nothing more clever than that on purpose.
 */
object Plan {
    const val GOAL_KM = 65
    private const val DAY_MS = 24 * 3600 * 1000L

    /** Longest ride of the last 14 days, in km. */
    fun recentLongestKm(rides: List<RideStats>, nowMs: Long): Double =
        rides.filter { nowMs - it.startMs < 14 * DAY_MS }.maxOfOrNull { it.distanceM / 1000 } ?: 0.0

    /** Distance for the next long ride. */
    fun nextLongRideKm(rides: List<RideStats>, nowMs: Long): Int {
        val longest = recentLongestKm(rides, nowMs)
        if (longest < 1) {
            // Nothing recent: restart from 80% of the longest ever, or 20 km.
            val ever = rides.maxOfOrNull { it.distanceM / 1000 } ?: 0.0
            return min(GOAL_KM, max(20, (ever * 0.8).roundToInt()))
        }
        return min(GOAL_KM, max(20, (longest * 1.1).roundToInt()))
    }

    /** Rough weeks left at +10% per week, counted from the next long ride so both numbers agree. */
    fun weeksToGoal(rides: List<RideStats>, nowMs: Long): Int {
        if (recentLongestKm(rides, nowMs) >= GOAL_KM) return 0
        var km = nextLongRideKm(rides, nowMs).toDouble()
        var weeks = 1                      // the next long ride is this week's
        while (km < GOAL_KM && weeks < 52) { km *= 1.1; weeks++ }
        return weeks
    }
}
