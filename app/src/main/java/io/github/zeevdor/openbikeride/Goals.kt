package io.github.zeevdor.openbikeride

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** The goals a ride can have. Order = order on the Goals screen and priority for the progress line. */
enum class GoalType(val title: String, val unit: String, val step: Int, val min: Int, val max: Int, val default: Int) {
    DISTANCE("Distance", "km", 1, 1, 300, 30),
    MOVING_TIME("Moving time", "min", 5, 5, 600, 90),
    TURN_AROUND("Out and back: turn around at", "km", 1, 1, 150, 15),   // unit switches to min
    HR_ZONE("Time in heart rate zone", "min", 5, 5, 300, 45),
    CADENCE("Time at cadence", "min", 5, 5, 300, 30),
    CLIMB("Climbing", "m", 25, 25, 3000, 200)
}

data class Goal(val type: GoalType, var on: Boolean, var value: Int, var byTime: Boolean = false,
                var rpm: Int = Zones.CADENCE_LOW) {
    /** Unit as shown; out-and-back can be by km or by minutes. */
    val unit get() = if (type == GoalType.TURN_AROUND && byTime) "min" else type.unit
    /** Out-and-back by time moves in 5 min steps up to 5 hours, like the other time goals. */
    val step get() = if (type == GoalType.TURN_AROUND && byTime) 5 else type.step
    val maxValue get() = if (type == GoalType.TURN_AROUND && byTime) 300 else type.max

    // Shown in the chosen units (km or miles, metres or feet); stored as whole km and metres.
    private val isDistance get() = type == GoalType.DISTANCE || (type == GoalType.TURN_AROUND && !byTime)
    private val isHeight get() = type == GoalType.CLIMB
    val shownUnit get() = when { isDistance -> Units.dist; isHeight -> Units.height; else -> unit }
    val shownStep get() = if (isHeight && Units.feet) 100 else step
    val shown: Int get() = when { isDistance -> Units.kmToShown(value); isHeight -> Units.mToShown(value); else -> value }
    fun setShown(v: Int) {
        value = (when { isDistance -> Units.shownToKm(v); isHeight -> Units.shownToM(v); else -> v }).coerceIn(type.min, maxValue)
    }
}

class GoalSet(val goals: List<Goal>) {
    val active get() = goals.filter { it.on }
    fun get(t: GoalType) = goals.first { it.type == t }

    fun toJson(): JSONObject = JSONObject().apply {
        for (g in goals) put(g.type.name, JSONObject().put("on", g.on).put("v", g.value).put("t", g.byTime).put("r", g.rpm))
    }

    fun copy() = GoalSet(goals.map { it.copy() })

    /** e.g. "30 km, 45 min in zone" */
    fun shortText(): String = active.joinToString(", ") { g ->
        when (g.type) {
            GoalType.DISTANCE -> Units.kmText(g.value)
            GoalType.MOVING_TIME -> "${hm(g.value)} riding"
            GoalType.TURN_AROUND -> "turn at ${if (g.byTime) hm(g.value) else Units.kmText(g.value)}"
            GoalType.HR_ZONE -> "${g.value} min in zone"
            GoalType.CADENCE -> "${g.value} min at ${g.rpm}+ rpm"
            GoalType.CLIMB -> "${Units.mText(g.value)} up"
        }
    }

    companion object {
        fun empty() = GoalSet(GoalType.values().map { Goal(it, false, it.default) })
        fun fromJson(o: JSONObject?): GoalSet {
            val base = empty()
            if (o == null) return base
            for (g in base.goals) {
                val j = o.optJSONObject(g.type.name) ?: continue
                g.on = j.optBoolean("on", false)
                g.byTime = j.optBoolean("t", false)
                g.value = j.optInt("v", g.type.default).coerceIn(g.type.min, g.maxValue)
                g.rpm = j.optInt("r", Zones.CADENCE_LOW).coerceIn(RPM_MIN, RPM_MAX)
            }
            return base
        }
        fun hm(min: Int) = String.format(Locale.US, "%d:%02d", min / 60, min % 60)
        const val RPM_MIN = 40
        const val RPM_MAX = 130
    }
}

/** Current goals (kept from the last ride) and named sets, in the app's private preferences. */
object GoalStore {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("goals", 0)

    fun current(ctx: Context): GoalSet =
        GoalSet.fromJson(prefs(ctx).getString("current", null)?.let { try { JSONObject(it) } catch (_: Exception) { null } })

    fun saveCurrent(ctx: Context, set: GoalSet) =
        prefs(ctx).edit().putString("current", set.toJson().toString()).apply()

    /** Saved sets by name, in the order they were saved. */
    fun sets(ctx: Context): List<Pair<String, GoalSet>> {
        val arr = try { JSONArray(prefs(ctx).getString("sets", "[]")) } catch (_: Exception) { JSONArray() }
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            o.optString("name").takeIf { it.isNotBlank() }?.let { it to GoalSet.fromJson(o.optJSONObject("goals")) }
        }
    }

    fun saveSet(ctx: Context, name: String, set: GoalSet) {
        val list = sets(ctx).filter { it.first != name } + (name to set)
        write(ctx, list)
    }

    fun deleteSet(ctx: Context, name: String) = write(ctx, sets(ctx).filter { it.first != name })

    private fun write(ctx: Context, list: List<Pair<String, GoalSet>>) {
        val arr = JSONArray()
        list.forEach { (n, s) -> arr.put(JSONObject().put("name", n).put("goals", s.toJson())) }
        prefs(ctx).edit().putString("sets", arr.toString()).apply()
    }

    /** Built-in set: this week's long ride from the plan. Null when there is no long-ride goal. */
    fun planSet(ctx: Context): GoalSet? {
        val rides = try { HistoryStore.load(ctx) } catch (_: Exception) { emptyList() }
        val km = Plan.next(rides, System.currentTimeMillis(), Plan.settings(ctx))?.km ?: return null
        return GoalSet.empty().apply { get(GoalType.DISTANCE).apply { on = true; value = km } }
    }
}

/** Progress of one goal during a ride. */
data class GoalProgress(val goal: Goal, val current: Double, val target: Double) {
    val fraction get() = if (target > 0) (current / target).coerceIn(0.0, 1.0).toFloat() else 0f
    val done get() = current >= target
}

/**
 * Follows the ride's goals once a second from the ride totals, and reports the moments
 * worth a vibration: halfway, goal reached, and the out-and-back turn-around point.
 */
class GoalTracker(val set: GoalSet) {
    private val halfSent = mutableSetOf<GoalType>()
    private var cadSeconds = 0L
    private val doneSent = mutableSetOf<GoalType>()

    /** Returns a message for a moment that needs a vibration and a banner, or null. */
    fun update(stats: RideStats, cadence: Int?): Pair<String, LongArray>? {
        set.active.firstOrNull { it.type == GoalType.CADENCE }?.let { g -> if (cadence != null && cadence >= g.rpm) cadSeconds++ }
        var event: Pair<String, LongArray>? = null
        for (p in progress(stats)) {
            val t = p.goal.type
            if (p.done && t !in doneSent) {
                doneSent.add(t); halfSent.add(t)
                event = if (t == GoalType.TURN_AROUND) "Turn around" to longArrayOf(0, 600, 200, 600, 200, 600)
                        else "Goal reached: ${label(p)}" to longArrayOf(0, 200, 120, 200, 120, 400)
            } else if (t != GoalType.TURN_AROUND && p.fraction >= 0.5f && t !in halfSent) {
                halfSent.add(t)
                if (event == null) event = "Halfway: ${label(p)}" to longArrayOf(0, 150)
            }
        }
        return event
    }

    fun progress(st: RideStats): List<GoalProgress> = set.active.map { g ->
        val cur = when (g.type) {
            GoalType.DISTANCE -> st.distanceM / 1000
            GoalType.MOVING_TIME -> st.movingSeconds / 60.0
            GoalType.TURN_AROUND -> if (g.byTime) st.movingSeconds / 60.0 else st.distanceM / 1000
            GoalType.HR_ZONE -> st.hrIn / 60.0
            GoalType.CADENCE -> cadSeconds / 60.0
            GoalType.CLIMB -> st.climbM
        }
        GoalProgress(g, cur, g.value.toDouble())
    }

    companion object {
        fun label(p: GoalProgress): String = when (p.goal.type) {
            GoalType.DISTANCE -> String.format(Locale.US, "%.1f of %s", Units.d(p.current * 1000), Units.kmText(p.goal.value))
            GoalType.MOVING_TIME -> "${GoalSet.hm(p.current.toInt())} of ${GoalSet.hm(p.goal.value)} riding"
            GoalType.TURN_AROUND -> if (p.goal.byTime) "turn-around at ${GoalSet.hm(p.goal.value)}" else "turn-around at ${Units.kmText(p.goal.value)}"
            GoalType.HR_ZONE -> "${p.current.toInt()} of ${p.goal.value} min in zone"
            GoalType.CADENCE -> "${p.current.toInt()} of ${p.goal.value} min at ${p.goal.rpm}+ rpm"
            GoalType.CLIMB -> "${Units.h(p.current).toInt()} of ${Units.mText(p.goal.value)} up"
        }
    }
}
