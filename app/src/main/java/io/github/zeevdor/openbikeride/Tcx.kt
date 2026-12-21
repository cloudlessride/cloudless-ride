package io.github.zeevdor.openbikeride

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream
import java.io.Writer
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Locale
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Reads Training Center XML (TCX) files, as exported by Google Health, Garmin, Strava and
 * others, and turns an activity into this app's ride file format (one row per second).
 * Uses Android's built-in XML parser; no external entities are resolved.
 */
object Tcx {
    class Point(val t: Long, val lat: Double?, val lon: Double?, val alt: Double?, val dist: Double?,
                val hr: Int?, val cad: Int?, val speedMs: Double?)

    /** One activity of a TCX file. Only Sport="Biking" is imported. */
    /** Longest activity accepted: a longer span means a broken timestamp or a recording left running. */
    const val MAX_SECONDS = 48 * 3600L

    class Activity(val sport: String, val points: List<Point>) {
        val tooLong get() = seconds > MAX_SECONDS
        val isCycling get() = sport.equals("Biking", ignoreCase = true)
        val startMs get() = points.first().t
        val seconds get() = (points.last().t - points.first().t) / 1000
        val distanceM: Double get() = cumulativeDistance(points).lastOrNull() ?: 0.0
    }

    private fun local(name: String) = name.substringAfter(':')

    private fun parseTime(v: String): Long? =
        try { Instant.parse(v).toEpochMilli() } catch (_: Exception) {
            try { OffsetDateTime.parse(v).toInstant().toEpochMilli() } catch (_: Exception) {
                try { LocalDateTime.parse(v).toInstant(ZoneOffset.UTC).toEpochMilli() } catch (_: Exception) { null }
            }
        }

    fun parse(input: InputStream): List<Activity> {
        val p = Xml.newPullParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        p.setInput(input, null)
        val activities = mutableListOf<Activity>()
        var sport = ""
        var points = mutableListOf<Point>()
        var inPoint = false; var inHr = false
        var t: Long? = null; var lat: Double? = null; var lon: Double? = null; var alt: Double? = null
        var dist: Double? = null; var hr: Int? = null; var cad: Int? = null; var spd: Double? = null
        val text = StringBuilder()
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> {
                    text.setLength(0)
                    when (local(p.name)) {
                        "Activity" -> { sport = p.getAttributeValue(null, "Sport") ?: ""; points = mutableListOf() }
                        "Trackpoint" -> {
                            inPoint = true
                            t = null; lat = null; lon = null; alt = null; dist = null; hr = null; cad = null; spd = null
                        }
                        "HeartRateBpm" -> inHr = true
                    }
                }
                XmlPullParser.TEXT -> text.append(p.text)
                XmlPullParser.END_TAG -> {
                    val v = text.toString().trim()
                    val name = local(p.name)
                    if (inPoint) when (name) {
                        "Time" -> t = parseTime(v)
                        "LatitudeDegrees" -> lat = v.toDoubleOrNull()
                        "LongitudeDegrees" -> lon = v.toDoubleOrNull()
                        "AltitudeMeters" -> alt = v.toDoubleOrNull()
                        "DistanceMeters" -> dist = v.toDoubleOrNull()
                        "Value" -> if (inHr) hr = v.toDoubleOrNull()?.roundToInt()
                        "HeartRateBpm" -> inHr = false
                        "Cadence" -> cad = v.toDoubleOrNull()?.roundToInt()?.takeIf { it in 0..240 }   // 255 = "no reading" in some files
                        "Speed" -> spd = v.toDoubleOrNull()
                        "Trackpoint" -> {
                            t?.let { points.add(Point(it, lat, lon, alt, dist, hr?.takeIf { h -> h in 25..250 }, cad, spd)) }
                            inPoint = false
                        }
                    }
                    if (name == "Activity") {
                        // Sorted, one point per second (the last one wins).
                        val clean = points.sortedBy { it.t }.associateBy { it.t / 1000 }.values.toList()
                        if (clean.size >= 2) activities.add(Activity(sport, clean))
                    }
                    text.setLength(0)
                }
            }
            ev = p.next()
        }
        return activities
    }

    /** Distance along the points: the file's own DistanceMeters when present, otherwise from positions. */
    fun cumulativeDistance(pts: List<Point>): DoubleArray {
        val out = DoubleArray(pts.size)
        // Trust the file's distance only if it has some (some exporters write 0 everywhere).
        val maxDist = pts.maxOfOrNull { it.dist ?: 0.0 } ?: 0.0
        val hasGps = pts.any { it.lat != null && it.lon != null }
        val fromFile = pts.count { it.dist != null } > pts.size / 2 && (maxDist > 0.0 || !hasGps)
        var lastLat: Double? = null; var lastLon: Double? = null
        for (i in pts.indices) {
            val prev = if (i > 0) out[i - 1] else 0.0
            val p = pts[i]
            out[i] = if (fromFile) maxOf(prev, p.dist ?: prev) else {
                val la = p.lat; val lo = p.lon
                var d = prev
                if (la != null && lo != null) {
                    if (lastLat != null && lastLon != null) d += haversine(lastLat, lastLon, la, lo)
                    lastLat = la; lastLon = lo
                }
                d
            }
        }
        return out
    }

    private fun haversine(la1: Double, lo1: Double, la2: Double, lo2: Double): Double {
        val r = 6371000.0
        val dLa = Math.toRadians(la2 - la1); val dLo = Math.toRadians(lo2 - lo1)
        val a = sin(dLa / 2) * sin(dLa / 2) + cos(Math.toRadians(la1)) * cos(Math.toRadians(la2)) * sin(dLo / 2) * sin(dLo / 2)
        return 2 * r * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }

    private fun f1(x: Double) = String.format(Locale.US, "%.1f", x)
    private fun f2(x: Double) = String.format(Locale.US, "%.2f", x)

    /**
     * Writes the activity as this app's ride file, one row per second. Between points the distance
     * is interpolated; across a gap of more than 10 s (a pause) you are counted as stopped, with no
     * heart rate or cadence. Speed comes from distance over 3 s, grade from altitude over 10 s.
     * Altitude goes in both altitude columns (TCX altitude is already above sea level).
     */
    fun writeCsv(a: Activity, bike: String, out: Writer) {
        require(!a.tooLong) { "activity too long" }
        val pts = a.points
        val cum = cumulativeDistance(pts)
        val t0 = pts.first().t / 1000 * 1000
        val n = ((pts.last().t - t0) / 1000).toInt() + 1
        val d = DoubleArray(n); val alt = arrayOfNulls<Double>(n)
        out.write("time,elapsed_s,heart_rate,cadence_rpm,speed_kmh,speed_source,distance_m,altitude_m,grade_pct,lat,lon,elevation_m,bike\n")
        var i = 0
        var lat: Double? = null; var lon: Double? = null
        var lastPausedS = -100   // speed and grade wait a few seconds after a pause, so a position jump isn't a spike
        val bikeName = Bike.csvSafe(bike)
        for (s in 0 until n) {
            val tMs = t0 + s * 1000L
            while (i + 1 < pts.size && pts[i + 1].t <= tMs) i++
            val p = pts[i]; val next = pts.getOrNull(i + 1)
            val fresh = tMs - p.t <= 10_000
            val paused = next != null && next.t - p.t > 10_000
            d[s] = if (next != null && !paused && next.t > p.t)
                cum[i] + (cum[i + 1] - cum[i]) * ((tMs - p.t).toDouble() / (next.t - p.t)).coerceIn(0.0, 1.0)
            else cum[i]
            if (paused || !fresh) lastPausedS = s
            alt[s] = p.alt ?: alt.getOrNull(s - 1)
            if (p.lat != null && p.lon != null) { lat = p.lat; lon = p.lon }
            val speed = when {
                !fresh -> 0.0
                p.speedMs != null && tMs - p.t <= 3000 -> p.speedMs * 3.6
                s >= 3 && s - lastPausedS > 3 -> (d[s] - d[s - 3]) / 3 * 3.6
                else -> null
            }
            val grade = if (s >= 10 && s - lastPausedS > 10) {
                val a1 = alt[s]; val a0 = alt[s - 10]; val dd = d[s] - d[s - 10]
                if (a1 != null && a0 != null && dd >= 20) (a1 - a0) / dd * 100 else null
            } else null
            val sb = StringBuilder(110)
            sb.append(Instant.ofEpochMilli(tMs)).append(',').append(s).append(',')
            sb.append(if (fresh) p.hr ?: "" else "").append(',').append(if (fresh) p.cad ?: "" else "").append(',')
            sb.append(speed?.let { f2(it) } ?: "").append(',').append("file").append(',')
            sb.append(f1(d[s])).append(',')
            sb.append(alt[s]?.let { f1(it) } ?: "").append(',')
            sb.append(grade?.let { f1(it) } ?: "").append(',')
            sb.append(lat ?: "").append(',').append(lon ?: "").append(',')
            sb.append(alt[s]?.let { f1(it) } ?: "").append(',')
            sb.append(bikeName).append('\n')
            out.write(sb.toString())
        }
    }
}
