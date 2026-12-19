package io.github.zeevdor.openbikeride

import android.content.Context
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.InputStream
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * A planned route from a GPX file, as a reference while riding.
 * Points are stored as flat metres east (x) and north (y) of the route's first point,
 * which is accurate enough for distances up to a few hundred km.
 */
class Route(
    val name: String,
    private val lat0: Double,
    private val lon0: Double,
    val xs: FloatArray,
    val ys: FloatArray,
    val ele: FloatArray?,     // null when the file has no elevations
    val cum: FloatArray       // distance along the route at each point, metres
) {
    val size get() = xs.size
    val totalM get() = cum[size - 1]
    private val mPerDegLon = cos(Math.toRadians(lat0)) * 111_320.0

    /** True when start and end are close together (a loop ride). */
    val isLoop get() = hypot((xs[0] - xs[size - 1]).toDouble(), (ys[0] - ys[size - 1]).toDouble()) < 200

    fun toX(lon: Double) = ((lon - lon0) * mPerDegLon).toFloat()
    fun toY(lat: Double) = ((lat - lat0) * 110_540.0).toFloat()

    companion object {
        /** Reads track points (trkpt) or, failing that, route points (rtept). */
        fun parse(input: InputStream, fallbackName: String): Route? {
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(input, null)
            val lats = ArrayList<Double>(); val lons = ArrayList<Double>(); val eles = ArrayList<Double?>()
            var name: String? = null
            var inPoint = false
            var inWaypoint = false        // <wpt> names must not become the route's name
            var tag: String? = null
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                when (parser.eventType) {
                    XmlPullParser.START_TAG -> {
                        tag = parser.name
                        if (tag == "wpt") inWaypoint = true
                        if (tag == "trkpt" || tag == "rtept") {
                            val la = parser.getAttributeValue(null, "lat")?.toDoubleOrNull()
                            val lo = parser.getAttributeValue(null, "lon")?.toDoubleOrNull()
                            if (la != null && lo != null) { lats.add(la); lons.add(lo); eles.add(null); inPoint = true }
                        }
                    }
                    XmlPullParser.TEXT -> {
                        val t = parser.text?.trim().orEmpty()
                        if (t.isNotEmpty()) {
                            if (inPoint && tag == "ele") eles[eles.size - 1] = t.toDoubleOrNull()
                            else if (!inPoint && !inWaypoint && tag == "name" && name == null) name = t
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        if (parser.name == "trkpt" || parser.name == "rtept") inPoint = false
                        if (parser.name == "wpt") inWaypoint = false
                        tag = null
                    }
                }
            }
            if (lats.size < 2) return null
            val lat0 = lats[0]; val lon0 = lons[0]
            val mLon = cos(Math.toRadians(lat0)) * 111_320.0
            // Thin out points closer than 5 m: same shape, less work every second.
            val xs = ArrayList<Float>(); val ys = ArrayList<Float>(); val es = ArrayList<Float>()
            val hasEle = eles.count { it != null } > eles.size / 2
            for (i in lats.indices) {
                val x = ((lons[i] - lon0) * mLon).toFloat()
                val y = ((lats[i] - lat0) * 110_540.0).toFloat()
                if (xs.isNotEmpty() && i != lats.size - 1 &&
                    hypot((x - xs.last()).toDouble(), (y - ys.last()).toDouble()) < 5) continue
                xs.add(x); ys.add(y)
                es.add((eles[i] ?: es.lastOrNull()?.toDouble() ?: 0.0).toFloat())
            }
            if (xs.size < 2) return null
            val cum = FloatArray(xs.size)
            for (i in 1 until xs.size)
                cum[i] = cum[i - 1] + hypot((xs[i] - xs[i - 1]).toDouble(), (ys[i] - ys[i - 1]).toDouble()).toFloat()
            return Route(name ?: fallbackName, lat0, lon0, xs.toFloatArray(), ys.toFloatArray(),
                if (hasEle) es.toFloatArray() else null, cum)
        }
    }
}

/** The loaded route lives in the app's private storage, so it survives restarts. */
object RouteStore {
    private fun file(ctx: Context) = File(ctx.filesDir, "route.gpx")
    private var cached: Route? = null
    private var cachedStamp = 0L

    fun load(ctx: Context): Route? {
        val f = file(ctx)
        if (!f.exists()) { cached = null; return null }
        if (cached != null && cachedStamp == f.lastModified()) return cached
        cached = try { f.inputStream().use { Route.parse(it, "Route") } } catch (_: Exception) { null }
        cachedStamp = f.lastModified()
        return cached
    }

    /** Copies a chosen GPX in; returns the route, or null if the file has no route in it. */
    fun save(ctx: Context, input: InputStream, fallbackName: String): Route? {
        val tmp = File(ctx.filesDir, "route_new.gpx")
        tmp.outputStream().use { input.copyTo(it) }
        val r = try { tmp.inputStream().use { Route.parse(it, fallbackName) } } catch (_: Exception) { null }
        if (r == null) { tmp.delete(); return null }
        tmp.renameTo(file(ctx))
        cached = null
        return load(ctx)
    }

    fun clear(ctx: Context) { file(ctx).delete(); cached = null }
}

/**
 * Where you are relative to the route, updated with each GPS fix.
 *  TO_ROUTE  not on it yet (start before it, or join later): guidance, no warnings
 *  ON        within 30 m for 5 s
 *  OFF       over 60 m for 10 s after being on it: one warning
 *  PAUSED    off for over 5 min or over 1 km: quiet
 *  DONE      reached the end: quiet, the ride carries on
 * Joining at 30 m but leaving only at 60 m stops flicker on wide roads or GPS noise.
 */
class RouteMatcher(val route: Route) {
    enum class State { TO_ROUTE, ON, OFF, PAUSED, DONE }

    var state = State.TO_ROUTE; private set
    var distanceM = Float.NaN; private set       // to the nearest point of the route
    var bearingDeg = 0f; private set             // from you to that point, 0 = north
    var progressM = 0f; private set              // where you are along the route
    var reversed = false; private set
    var coveredM = 0f; private set               // route length ridden along, 100 m steps
    /** Changes to OFF or DONE, for the warning vibration. */
    var event: State? = null

    private var nearCount = 0
    private var globalNearCount = 0
    private var farCount = 0
    private var offSinceMs = 0L
    private var wrongWayCount = 0
    private val bins = BooleanArray((route.totalM / 100).toInt() + 2)

    val remainingM get() = if (reversed) progressM else route.totalM - progressM

    private class Hit(val dist: Float, val s: Float, val seg: Int, val px: Float, val py: Float)

    /** Nearest point on the route, searching only between route distances [from, to]. */
    private fun nearest(x: Float, y: Float, from: Float, to: Float, heading: Float?): Hit? {
        var best: Hit? = null
        val first = segAt(from); val last = segAt(to)
        for (i in first..last) {
            val ax = route.xs[i]; val ay = route.ys[i]
            val bx = route.xs[i + 1]; val by = route.ys[i + 1]
            val dx = bx - ax; val dy = by - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 > 0) (((x - ax) * dx + (y - ay) * dy) / len2).coerceIn(0f, 1f) else 0f
            val px = ax + t * dx; val py = ay + t * dy
            var d = hypot((x - px).toDouble(), (y - py).toDouble()).toFloat()
            // Where the route passes the same spot twice, prefer the leg going your way.
            if (heading != null && len2 > 0) {
                val segDir = Math.toDegrees(atan2(dx.toDouble(), dy.toDouble())).toFloat()
                if (angleDiff(segDir, heading) > 110 && !reversed) d += 25f
            }
            val s = route.cum[i] + t * sqrt(len2)
            if (best == null || d < best.dist) best = Hit(d, s, i, px, py)
        }
        return best
    }

    private fun segAt(s: Float): Int {
        val c = route.cum
        var lo = 0; var hi = c.size - 2
        val target = s.coerceIn(0f, route.totalM)
        while (lo < hi) { val mid = (lo + hi + 1) / 2; if (c[mid] <= target) lo = mid else hi = mid - 1 }
        return lo
    }

    /**
     * One GPS fix in route metres. heading: GPS direction of travel (null when unknown),
     * speedMs: ground speed, accuracyM: GPS accuracy, nowMs: steady clock.
     */
    fun update(x: Float, y: Float, heading: Float?, speedMs: Float, accuracyM: Float, nowMs: Long) {
        if (accuracyM > 25f) return                      // weak GPS: hold the state
        val total = route.totalM
        val hit = when (state) {
            State.ON -> if (reversed) nearest(x, y, progressM - 3000, progressM + 300, heading)
                        else nearest(x, y, progressM - 300, progressM + 3000, heading)
            State.OFF -> if (reversed) nearest(x, y, progressM - 10000, progressM + 500, heading)
                         else nearest(x, y, progressM - 500, progressM + 10000, heading)
            else -> nearest(x, y, 0f, total, heading)
        } ?: return
        // Outside the search window, still report how far the route really is.
        val global = if (state == State.ON || state == State.OFF) nearest(x, y, 0f, total, null) else hit
        val shown = if (global != null && global.dist < hit.dist - 50) global else hit
        distanceM = shown.dist
        bearingDeg = ((Math.toDegrees(atan2((shown.px - x).toDouble(), (shown.py - y).toDouble())) + 360) % 360).toFloat()

        val moving = speedMs > 0.55f                     // 2 km/h: stopped means no changes
        if (!moving && state != State.TO_ROUTE) return

        when (state) {
            State.TO_ROUTE, State.PAUSED -> {
                if (hit.dist <= 30) nearCount++ else nearCount = 0
                if (nearCount >= 5) join(hit, heading)
            }
            State.ON -> {
                progressM = hit.s
                markCovered()
                checkDirection(hit, heading)
                if (hit.dist > 60) farCount++ else farCount = 0
                if (farCount >= 10) { state = State.OFF; offSinceMs = nowMs; event = State.OFF; farCount = 0
                    DebugLog.add("route: off route at ${progressM.toInt()} m") }
                // Done needs some of the route actually ridden, so joining near the end isn't "done" at once.
                else if (remainingM < 100 && (coveredM >= 300f || total < 500f) && (!route.isLoop || coveredM > total * 0.5f)) {
                    state = State.DONE; event = State.DONE; DebugLog.add("route: done")
                }
            }
            State.OFF -> {
                if (hit.dist <= 30) nearCount++ else nearCount = 0
                // Also rejoin anywhere on the route: turned back far, or a long shortcut.
                if (global != null && global.dist <= 30) globalNearCount++ else globalNearCount = 0
                if (nearCount >= 3) { state = State.ON; progressM = hit.s; nearCount = 0; globalNearCount = 0
                    DebugLog.add("route: back on at ${progressM.toInt()} m") }
                else if (globalNearCount >= 5 && global != null) { state = State.ON; progressM = global.s
                    nearCount = 0; globalNearCount = 0
                    DebugLog.add("route: rejoined further away, at ${progressM.toInt()} m") }
                else if (nowMs - offSinceMs > 5 * 60_000L || hit.dist > 1000) {
                    state = State.PAUSED; DebugLog.add("route: paused")
                }
            }
            State.DONE -> {}
        }
    }

    private fun join(hit: Hit, heading: Float?) {
        val i = hit.seg
        val segDir = Math.toDegrees(atan2((route.xs[i + 1] - route.xs[i]).toDouble(),
            (route.ys[i + 1] - route.ys[i]).toDouble())).toFloat()
        // Riding against the route's direction: treat it as the route in reverse.
        if (heading != null && angleDiff(segDir, heading) > 120) reversed = true
        progressM = hit.s
        state = State.ON
        nearCount = 0; farCount = 0
        DebugLog.add("route: joined at ${progressM.toInt()} m${if (reversed) ", reversed" else ""}")
    }

    /** 20 moving fixes against the route's direction on it: switch to reversed. */
    private fun checkDirection(hit: Hit, heading: Float?) {
        if (heading == null) return
        val i = hit.seg
        val segDir = Math.toDegrees(atan2((route.xs[i + 1] - route.xs[i]).toDouble(),
            (route.ys[i + 1] - route.ys[i]).toDouble())).toFloat()
        val against = angleDiff(segDir, heading) > 120
        if (against != reversed) wrongWayCount++ else wrongWayCount = 0
        if (wrongWayCount >= 20) { reversed = !reversed; wrongWayCount = 0
            DebugLog.add("route: direction now ${if (reversed) "reversed" else "forward"}") }
    }

    private fun markCovered() {
        val b = (progressM / 100).toInt().coerceIn(0, bins.size - 1)
        if (!bins[b]) { bins[b] = true; coveredM = bins.count { it } * 100f }
    }

    /** The next climb ahead along the route: distance to its foot and its height gain. */
    fun nextClimb(): Pair<Float, Float>? {
        val e = route.ele ?: return null
        if (state != State.ON) return null
        val step = if (reversed) -1 else 1
        var i = segAt(progressM) + if (reversed) 0 else 1
        var low = e[i.coerceIn(0, e.size - 1)]; var lowS = route.cum[i.coerceIn(0, e.size - 1)]
        var high = low
        var climbing = false
        while (i in 0 until route.size && abs(route.cum[i] - progressM) < 15_000) {
            val h = e[i]
            if (!climbing) {
                if (h < low) { low = h; lowS = route.cum[i] }
                if (h - low >= 30) { climbing = true; high = h }
            } else {
                if (h > high) high = h
                if (high - h > 10) break               // top reached
            }
            i += step
        }
        if (!climbing) return null
        return abs(lowS - progressM) to (high - low)
    }

    companion object {
        fun angleDiff(a: Float, b: Float): Float { val d = abs(((a - b) % 360 + 360) % 360); return if (d > 180) 360 - d else d }
        fun compass(deg: Float) = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")[(((deg + 22.5f) % 360) / 45).toInt() % 8]
    }
}
