package io.github.zeevdor.openbikeride

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * A bike profile. The wheel circumference is that of the wheel carrying the speed sensor
 * (front or rear hub); only that wheel is measured. Without a speed sensor it isn't used:
 * speed and distance come from GPS.
 */
data class Bike(val id: String, val name: String, val type: String, val circumferenceMm: Int,
                val sensorWheel: String = FRONT) {
    val wheelLabel get() = if (sensorWheel == REAR) "rear" else "front"

    /** Name as stored in ride files: no commas or line breaks. */
    val csvName get() = csvSafe(name)

    companion object {
        val TYPES = listOf("MTB", "Road", "Gravel", "Hybrid", "E-bike", "Other")
        const val FRONT = "front"
        const val REAR = "rear"
        const val MIN_MM = 1000
        const val MAX_MM = 3000
        fun csvSafe(s: String) = s.replace(Regex("[,\\r\\n\"]"), " ").trim()
    }
}

/**
 * Common tyre sizes and their rolling circumference in mm (standard tables, rounded).
 * Real values depend on the tyre and its pressure: the wheel check after a ride fine-tunes it.
 */
object Tyres {
    val SIZES = listOf(
        "29 x 2.1" to 2288, "29 x 2.2" to 2298, "29 x 2.25" to 2305, "29 x 2.3" to 2326, "29 x 2.4" to 2345,
        "27.5 x 2.1" to 2148, "27.5 x 2.25" to 2182, "27.5 x 2.4" to 2200,
        "26 x 1.95" to 2050, "26 x 2.1" to 2068, "26 x 2.25" to 2070,
        "700 x 23C" to 2096, "700 x 25C" to 2105, "700 x 28C" to 2136, "700 x 32C" to 2155,
        "700 x 35C" to 2168, "700 x 38C" to 2180, "700 x 40C" to 2200, "700 x 45C" to 2242
    )
    fun labelFor(mm: Int) = SIZES.firstOrNull { it.second == mm }?.first
}

/** Bikes, kept in the app's private storage. There is always at least one. */
object BikeStore {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("bikes", 0)
    private val DEFAULT = Bike("bike1", "MTB 29er", "MTB", 2305)

    @Synchronized
    fun all(ctx: Context): List<Bike> {
        val json = prefs(ctx).getString("list", null) ?: return listOf(DEFAULT).also { save(ctx, it) }
        val list = try {
            val a = JSONArray(json)
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                Bike(o.getString("id"), o.getString("name"), o.optString("type", "Other"),
                    o.optInt("mm", DEFAULT.circumferenceMm).coerceIn(Bike.MIN_MM, Bike.MAX_MM),
                    if (o.optString("wheel") == Bike.REAR) Bike.REAR else Bike.FRONT)
            }
        } catch (_: Exception) { emptyList() }
        return list.ifEmpty { listOf(DEFAULT).also { save(ctx, it) } }
    }

    @Synchronized
    fun save(ctx: Context, bikes: List<Bike>) {
        val a = JSONArray()
        bikes.forEach { a.put(JSONObject().put("id", it.id).put("name", it.name).put("type", it.type).put("mm", it.circumferenceMm).put("wheel", it.sensorWheel)) }
        prefs(ctx).edit().putString("list", a.toString()).apply()
    }

    fun active(ctx: Context): Bike {
        val bikes = all(ctx)
        val id = prefs(ctx).getString("active", null)
        return bikes.firstOrNull { it.id == id } ?: bikes.first()
    }

    fun setActive(ctx: Context, id: String) = prefs(ctx).edit().putString("active", id).apply()

    /** Add or replace (by id). */
    fun put(ctx: Context, bike: Bike) {
        val list = all(ctx).toMutableList()
        val i = list.indexOfFirst { it.id == bike.id }
        if (i >= 0) list[i] = bike else list.add(bike)
        save(ctx, list)
    }

    /** Delete a bike; the last one can't be deleted. */
    fun delete(ctx: Context, id: String): Boolean {
        val list = all(ctx)
        if (list.size <= 1) return false
        save(ctx, list.filter { it.id != id })
        return true
    }

    fun newId(ctx: Context): String {
        val used = all(ctx).map { it.id }.toSet()
        var n = used.size + 1
        while ("bike$n" in used) n++
        return "bike$n"
    }
}

/**
 * Paired sensors, by role: heart rate, cadence and speed. Cadence and speed can be two
 * S3+ sensors (one in each mode) or one combined sensor in both roles.
 * Also keeps each sensor's name, last battery level and when it was last connected.
 */
object SensorStore {
    const val HR = "hr"
    const val CAD = "cad"
    const val SPD = "spd"
    val ROLES = listOf(HR, CAD, SPD)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("sensors", 0)

    /** Up to 0.16 there was one speed/cadence slot ("csc"); it becomes the cadence slot. */
    fun migrate(ctx: Context) {
        val p = prefs(ctx)
        val old = p.getString("csc", null) ?: return
        val e = p.edit().remove("csc")
        if (p.getString(CAD, null) == null && p.getString(SPD, null) == null) e.putString(CAD, old)
        e.apply()
    }

    fun address(ctx: Context, role: String): String? = prefs(ctx).getString(role, null)
    fun rolesOf(ctx: Context, address: String) = ROLES.filter { address(ctx, it) == address }
    fun name(ctx: Context, role: String): String? = prefs(ctx).getString("name_$role", null)
    fun battery(ctx: Context, role: String): Int? = prefs(ctx).getInt("bat_$role", -1).takeIf { it >= 0 }
    fun seenMs(ctx: Context, role: String): Long = prefs(ctx).getLong("seen_$role", 0L)

    fun set(ctx: Context, role: String, address: String, name: String?) {
        val e = prefs(ctx).edit()
        if (address(ctx, role) != address) e.remove("bat_$role").remove("seen_$role")
        e.putString(role, address)
        if (name.isNullOrBlank()) e.remove("name_$role") else e.putString("name_$role", name)
        e.apply()
    }

    fun forget(ctx: Context, role: String) =
        prefs(ctx).edit().remove(role).remove("name_$role").remove("bat_$role").remove("seen_$role").apply()

    fun forgetAll(ctx: Context) = prefs(ctx).edit().clear().apply()

    /** Exchange two roles, for example when the two S3+ sensors were swapped between modes. */
    fun swap(ctx: Context, a: String, b: String) {
        val p = prefs(ctx)
        val va = listOf(a, "name_$a", "bat_$a", "seen_$a")
        val vb = listOf(b, "name_$b", "bat_$b", "seen_$b")
        val all = p.all
        val e = p.edit()
        for (i in va.indices) {
            e.remove(va[i]); e.remove(vb[i])
            when (val x = all[vb[i]]) { is String -> e.putString(va[i], x); is Int -> e.putInt(va[i], x); is Long -> e.putLong(va[i], x) }
            when (val x = all[va[i]]) { is String -> e.putString(vb[i], x); is Int -> e.putInt(vb[i], x); is Long -> e.putLong(vb[i], x) }
        }
        e.apply()
    }

    /** Move a role's sensor to another, empty role. */
    fun move(ctx: Context, from: String, to: String) {
        val addr = address(ctx, from) ?: return
        val name = name(ctx, from)
        forget(ctx, from)
        set(ctx, to, addr, name)
    }

    fun noteSeen(ctx: Context, role: String) = prefs(ctx).edit().putLong("seen_$role", System.currentTimeMillis()).apply()
    fun noteBattery(ctx: Context, role: String, pct: Int) = prefs(ctx).edit().putInt("bat_$role", pct).apply()

    fun label(role: String) = when (role) { HR -> "Heart rate"; CAD -> "Cadence"; else -> "Speed" }
}
