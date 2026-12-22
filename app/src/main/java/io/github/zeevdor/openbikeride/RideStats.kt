package io.github.zeevdor.openbikeride

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import java.io.File
import java.time.Instant
import java.util.Locale

/**
 * Totals for one ride, built from the once-per-second readings. The same code
 * summarises a live ride and an older ride file, so both give the same numbers.
 */
class RideStats(val name: String, val startMs: Long) {
    var seconds = 0L; private set          // ride time from Start to Stop
    var movingSeconds = 0L; private set    // rolling or pedaling
    var distanceM = 0.0; private set
    var climbM = 0.0; private set
    var hrCount = 0L; private set
    var hrSum = 0L; private set
    var hrMax = 0; private set
    var hrBelow = 0L; private set
    var hrIn = 0L; private set
    var hrAbove = 0L; private set
    var cadCount = 0L; private set          // seconds with pedaling (cadence > 0)
    var cadSum = 0L; private set
    var cadBelow = 0L; private set
    var cadIn = 0L; private set
    var cadAbove = 0L; private set
    var goalsMet = 0
    var goalsTotal = 0
    var cscBattery: Int? = null
    var spdBattery: Int? = null
    var hrBattery: Int? = null
    /** Bike name as recorded (empty for rides before 0.17). */
    var bike = ""

    private var climbRef: Double? = null

    fun add(elapsedS: Long, hr: Int?, cad: Int?, speedKmh: Double?, distM: Double, altM: Double?) {
        seconds = elapsedS
        distanceM = distM
        if ((speedKmh ?: 0.0) > 3.0 || (cad ?: 0) > 0) movingSeconds++
        if (hr != null) {
            hrCount++; hrSum += hr; if (hr > hrMax) hrMax = hr
            when {
                hr < Zones.HR_LOW -> hrBelow++
                hr > Zones.HR_HIGH -> hrAbove++
                else -> hrIn++
            }
        }
        if (cad != null && cad > 0) {
            cadCount++; cadSum += cad
            when {
                cad < Zones.CADENCE_LOW -> cadBelow++
                cad > Zones.CADENCE_HIGH -> cadAbove++
                else -> cadIn++
            }
        }
        // Climbing: count rises of 3 m or more, so barometer noise doesn't add up.
        if (altM != null) {
            val ref = climbRef
            if (ref == null || altM < ref) climbRef = altM
            else if (altM - ref >= 3.0) { climbM += altM - ref; climbRef = altM }
        }
    }

    val hrAvg get() = if (hrCount > 0) (hrSum / hrCount).toInt() else null
    val cadAvg get() = if (cadCount > 0) (cadSum / cadCount).toInt() else null
    val avgSpeedKmh get() = if (movingSeconds > 0) distanceM / movingSeconds * 3.6 else 0.0
    fun pct(part: Long, whole: Long) = if (whole > 0) (part * 100 / whole).toInt() else 0

    /** One line for the history file. */
    /** Take the zone counts from a fresh reading of the same ride (after the rider's zones changed). */
    fun takeZoneCounts(o: RideStats) {
        // Sums and counts together, so averages always match the zone shares.
        hrCount = o.hrCount; hrSum = o.hrSum; hrMax = o.hrMax; hrBelow = o.hrBelow; hrIn = o.hrIn; hrAbove = o.hrAbove
        cadCount = o.cadCount; cadSum = o.cadSum; cadBelow = o.cadBelow; cadIn = o.cadIn; cadAbove = o.cadAbove
    }

    fun toLine() = listOf(
        name, startMs, seconds, movingSeconds, String.format(Locale.US, "%.0f", distanceM),
        String.format(Locale.US, "%.0f", climbM), hrCount, hrSum, hrMax, hrBelow, hrIn, hrAbove,
        cadCount, cadSum, cadBelow, cadIn, cadAbove, goalsMet, goalsTotal, Bike.csvSafe(bike)
    ).joinToString(",")

    companion object {
        fun fromLine(line: String): RideStats? = try {
            val f = line.split(',')
            RideStats(f[0], f[1].toLong()).apply {
                seconds = f[2].toLong(); movingSeconds = f[3].toLong()
                distanceM = f[4].toDouble(); climbM = f[5].toDouble()
                hrCount = f[6].toLong(); hrSum = f[7].toLong(); hrMax = f[8].toInt()
                hrBelow = f[9].toLong(); hrIn = f[10].toLong(); hrAbove = f[11].toLong()
                cadCount = f[12].toLong(); cadSum = f[13].toLong()
                cadBelow = f[14].toLong(); cadIn = f[15].toLong(); cadAbove = f[16].toLong()
                if (f.size >= 19) { goalsMet = f[17].toInt(); goalsTotal = f[18].toInt() }
                if (f.size >= 20) bike = f[19]
            }
        } catch (_: Exception) { null }
    }
}

/**
 * All rides, newest last. Kept in the app's private storage as one short line per ride.
 * Ride files already in Downloads/OpenBikeRide are added the first time History opens.
 */
/** First column names of every ride file this app writes. */
const val RIDE_HEADER = "time,elapsed_s"

object HistoryStore {
    private fun file(ctx: Context) = File(ctx.filesDir, "history.csv")

    @Synchronized
    fun load(ctx: Context): List<RideStats> {
        val f = file(ctx)
        if (!f.exists()) return emptyList()
        return f.readLines().mapNotNull { RideStats.fromLine(it) }
            .distinctBy { it.name }.sortedBy { it.startMs }
    }

    @Synchronized
    fun append(ctx: Context, s: RideStats) {
        if (s.seconds < 60) return  // ignore accidental Start/Stop
        file(ctx).appendText(s.toLine() + "\n")
    }

    /**
     * Recount every ride's time in each zone with the rider's current zones, from the ride files.
     * Rides whose file is gone keep their old counts. Returns (recounted, missing). Runs off the main thread.
     */
    @Synchronized
    fun recountZones(ctx: Context): Pair<Int, Int> {
        val rides = load(ctx)
        val resolver = ctx.contentResolver
        var done = 0; var missing = 0
        for (r in rides) {
            val id = resolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Downloads._ID),
                "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} = ?",
                arrayOf("${r.name}.csv", android.os.Environment.DIRECTORY_DOWNLOADS + "/OpenBikeRide/"), null)
                ?.use { if (it.moveToFirst()) it.getLong(0) else null }
            val fresh = id?.let {
                try {
                    resolver.openInputStream(ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, it))
                        ?.bufferedReader()?.use { b -> parse(r.name, b.readLines()) }
                } catch (_: Exception) { null }
            }
            if (fresh == null) { missing++; continue }
            r.takeZoneCounts(fresh); done++
        }
        // Write a new file and swap it in, so an interruption can't leave half a history.
        val tmp = File(ctx.filesDir, "history.csv.tmp")
        tmp.writeText(rides.joinToString("") { it.toLine() + "\n" })
        if (!tmp.renameTo(file(ctx))) { file(ctx).writeText(tmp.readText()); tmp.delete() }
        return done to missing
    }

    /** Summarise ride files that aren't in the history yet. Runs off the main thread. */
    @Synchronized
    fun backfill(ctx: Context): Int {
        val known = load(ctx).map { it.name }.toSet()
        val resolver = ctx.contentResolver
        val projection = arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME)
        // Any CSV of this app's in Downloads/OpenBikeRide, whatever its name; the header check in parse()
        // keeps out non-rides. (Exports in Downloads itself are not ride files.)
        val sel = "${MediaStore.Downloads.RELATIVE_PATH} = ? AND ${MediaStore.Downloads.DISPLAY_NAME} LIKE '%.csv' " +
            "AND ${MediaStore.Downloads.DISPLAY_NAME} NOT LIKE '%_debug.csv'"
        var added = 0
        resolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, projection, sel,
            arrayOf(android.os.Environment.DIRECTORY_DOWNLOADS + "/OpenBikeRide/"), null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1).removeSuffix(".csv")
                if (name in known || name.endsWith("_debug")) continue
                val uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0))
                val stats = try {
                    resolver.openInputStream(uri)?.bufferedReader()?.use { parse(name, it.readLines()) }
                } catch (_: Exception) { null }
                if (stats != null) { append(ctx, stats); added++ }
            }
        }
        return added
    }

    /** Rebuild the totals from a ride file. Files with gaps (from the 0.5 bug) are skipped. */
    private fun parse(name: String, lines: List<String>): RideStats? {
        if (lines.firstOrNull()?.startsWith(RIDE_HEADER) != true) return null
        val bikeCol = lines[0].split(',').indexOf("bike")
        val rows = lines.drop(1).map { it.split(',') }.filter { it.size >= 9 }
        if (rows.size < 60) return null
        val start = try { Instant.parse(rows[0][0]).toEpochMilli() } catch (_: Exception) { return null }
        val stats = RideStats(name, start)
        if (bikeCol >= 0) stats.bike = rows[0].getOrNull(bikeCol).orEmpty()
        for (r in rows) {
            stats.add(
                elapsedS = r[1].toLongOrNull() ?: continue,
                hr = r[2].toIntOrNull(), cad = r[3].toIntOrNull(),
                speedKmh = r[4].toDoubleOrNull(), distM = r[6].toDoubleOrNull() ?: 0.0,
                altM = r[7].toDoubleOrNull()
            )
        }
        // A healthy file has about one row per second.
        if (stats.seconds > rows.size * 2) return null
        return stats
    }
}
