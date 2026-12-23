package io.github.cloudlessride

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONObject
import java.io.InputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Export: a backup ZIP (to move to a new phone) and a rides table CSV (for analysis).
 * Restore of the backup goes through the normal import (RideImporter), which reads it.
 *
 * Backup layout:
 *   cloudless-ride-backup.json   what it is, which parts it holds (open-bike-ride-backup.json before 0.27)
 *   rides/<name>.csv              every ride file from Downloads/CloudlessRide
 *   settings/<group>.json         bikes, rider zones, long-ride goal, tiles, goals
 *   settings/sensors.json         paired sensors, only if chosen (Bluetooth addresses)
 */
object Backup {
    const val MANIFEST = "cloudless-ride-backup.json"
    const val FORMAT = "cloudless-ride-backup"
    /** Backups made before the rename (Open Bike Ride, up to 0.26) still restore. */
    private const val OLD_MANIFEST = "open-bike-ride-backup.json"
    private const val OLD_FORMAT = "open-bike-ride-backup"
    private const val RIDES = "rides/"
    /** Each ride's goals tally (met of total): not in the ride files, so it travels with the backup. */
    private const val GOALS = "goals-results.json"
    private const val SETTINGS = "settings/"
    /** Setting groups that a backup may hold, and that a restore may write. */
    val SETTING_GROUPS = listOf("bikes", "rider", "plan", "display", "goals", RideFeel.GROUP)
    const val SENSORS = "sensors"
    /** A ride file inside a backup larger than this is skipped, the others still read (protects against broken or hostile files). */
    const val MAX_ENTRY_BYTES = 64L * 1024 * 1024

    private val RIDE_DIR = Environment.DIRECTORY_DOWNLOADS + "/CloudlessRide/"

    class Saved(val uri: Uri, val fileName: String, val rides: Int)

    /** Every ride file of this app in Downloads/CloudlessRide: (name without .csv, content uri). */
    fun rideFiles(ctx: Context): List<Pair<String, Uri>> {
        val out = mutableListOf<Pair<String, Uri>>()
        ctx.contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME),
            "${MediaStore.Downloads.RELATIVE_PATH} = ? AND ${MediaStore.Downloads.DISPLAY_NAME} LIKE '%.csv' " +
                "AND ${MediaStore.Downloads.DISPLAY_NAME} NOT LIKE '%_debug.csv'",
            arrayOf(RIDE_DIR), null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1).removeSuffix(".csv")
                out.add(name to ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0)))
            }
        }
        return out
    }

    /** A new file in Downloads (not the ride folder, so it is never taken for a ride). */
    private fun newDownload(ctx: Context, fileName: String, mime: String): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        }
        return ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
    }

    private fun today() = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)

    /** Write the backup ZIP to Downloads. Runs off the main thread. */
    fun exportZip(ctx: Context, settings: Boolean, sensors: Boolean): Saved {
        val fileName = "cloudless-ride-backup-${today()}.zip"
        val uri = newDownload(ctx, fileName, "application/zip") ?: throw IllegalStateException("can't create file")
        val rides = rideFiles(ctx)
        try {
            ctx.contentResolver.openOutputStream(uri)!!.use { os ->
                ZipOutputStream(os.buffered()).use { zip ->
                    val manifest = JSONObject()
                        .put("format", FORMAT).put("version", 1)
                        .put("app", AppInfo.version(ctx)).put("created", Instant.now().toString())
                        .put("rides", rides.size).put("settings", settings).put("sensors", sensors)
                    val goals = JSONObject()
                    HistoryStore.load(ctx).filter { it.goalsTotal > 0 }
                        .forEach { goals.put(it.name, org.json.JSONArray().put(it.goalsMet).put(it.goalsTotal)) }
                    manifest.put("goals", goals.length())
                    zip.putNextEntry(ZipEntry(MANIFEST)); zip.write(manifest.toString(1).toByteArray()); zip.closeEntry()
                    zip.putNextEntry(ZipEntry(GOALS)); zip.write(JSONObject().put("rides", goals).toString().toByteArray()); zip.closeEntry()
                    for ((name, rideUri) in rides) {
                        ctx.contentResolver.openInputStream(rideUri)?.use { input ->
                            zip.putNextEntry(ZipEntry("$RIDES$name.csv")); input.copyTo(zip); zip.closeEntry()
                        }
                    }
                    val groups = (if (settings) SETTING_GROUPS else emptyList()) + (if (sensors) listOf(SENSORS) else emptyList())
                    for (g in groups) {
                        zip.putNextEntry(ZipEntry("$SETTINGS$g.json"))
                        zip.write(prefsToJson(ctx, g).toString(1).toByteArray()); zip.closeEntry()
                    }
                }
            }
        } catch (e: Exception) {
            ctx.contentResolver.delete(uri, null, null); throw e
        }
        return Saved(uri, nameOf(ctx, uri, fileName), rides.size)
    }

    /** The insights test feedback log, copied to Downloads. It holds no locations or sensor addresses. */
    fun exportInsightsLog(ctx: Context): Saved {
        val fileName = "cloudless-ride-insights-log-${today()}.csv"
        val uri = newDownload(ctx, fileName, "text/csv") ?: throw IllegalStateException("can't create file")
        try {
            ctx.contentResolver.openOutputStream(uri)!!.use { o -> RideInsights.logFile(ctx).inputStream().use { it.copyTo(o) } }
        } catch (e: Exception) {
            ctx.contentResolver.delete(uri, null, null); throw e
        }
        return Saved(uri, nameOf(ctx, uri, fileName), 0)
    }

    /** One row per ride, for a spreadsheet or another app. No locations, no sensor addresses. */
    fun exportTable(ctx: Context): Saved {
        val rides = HistoryStore.load(ctx).sortedBy { it.startMs }
        val fileName = "cloudless-ride-rides-${today()}.csv"
        val uri = newDownload(ctx, fileName, "text/csv") ?: throw IllegalStateException("can't create file")
        val zone = ZoneId.systemDefault()
        val d = DateTimeFormatter.ofPattern("yyyy-MM-dd"); val t = DateTimeFormatter.ofPattern("HH:mm")
        fun pct(part: Long, all: Long) = if (all > 0) (part * 100 / all).toString() else ""
        fun hms(s: Long) = String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60)
        try {
            ctx.contentResolver.openOutputStream(uri)!!.bufferedWriter().use { w ->
                w.write("date,start,bike,distance_km,ride_time,moving_time,avg_speed_kmh,climb_m,avg_hr,max_hr,avg_cadence," +
                    "hr_below_pct,hr_in_zone_pct,hr_above_pct,cadence_below_pct,cadence_in_zone_pct,cadence_above_pct,goals_met,goals_total,file," +
                    "effort,feel_tags\n")
                for (r in rides) {
                    val at = Instant.ofEpochMilli(r.startMs).atZone(zone)
                    val feel = RideFeel.get(ctx, r.name)   // read once per ride
                    w.write(listOf(at.format(d), at.format(t), Bike.csvSafe(r.bike),
                        String.format(Locale.US, "%.2f", r.distanceM / 1000), hms(r.seconds), hms(r.movingSeconds),
                        String.format(Locale.US, "%.1f", r.avgSpeedKmh), String.format(Locale.US, "%.0f", r.climbM),
                        r.hrAvg?.toString() ?: "", if (r.hrMax > 0) r.hrMax.toString() else "", r.cadAvg?.toString() ?: "",
                        pct(r.hrBelow, r.hrCount), pct(r.hrIn, r.hrCount), pct(r.hrAbove, r.hrCount),
                        pct(r.cadBelow, r.cadCount), pct(r.cadIn, r.cadCount), pct(r.cadAbove, r.cadCount),
                        r.goalsMet, r.goalsTotal, r.name + ".csv",
                        feel.effort?.label.orEmpty(),
                        RideFeel.Tag.values().filter { it in feel.tags }.joinToString(";") { it.label }).joinToString(",") + "\n")
                }
            }
        } catch (e: Exception) {
            ctx.contentResolver.delete(uri, null, null); throw e
        }
        return Saved(uri, nameOf(ctx, uri, fileName), rides.size)
    }

    // --- Settings to and from JSON, keeping each value's type ---

    private fun prefsToJson(ctx: Context, group: String): JSONObject {
        val o = JSONObject()
        for ((k, v) in ctx.getSharedPreferences(group, 0).all) {
            val e = when (v) {
                is String -> JSONObject().put("t", "s").put("v", v)
                is Int -> JSONObject().put("t", "i").put("v", v)
                is Long -> JSONObject().put("t", "l").put("v", v)
                is Boolean -> JSONObject().put("t", "b").put("v", v)
                is Float -> JSONObject().put("t", "f").put("v", v.toDouble())
                else -> null
            }
            if (e != null) o.put(k, e)
        }
        return o
    }

    /** Replace a setting group with the backup's. Unknown groups are ignored. */
    fun restoreGroup(ctx: Context, group: String, json: String) {
        if (group !in SETTING_GROUPS && group != SENSORS) return
        val o = JSONObject(json)
        val prefs = ctx.getSharedPreferences(group, 0)
        // How rides felt is per ride: merge, keeping what this phone already has. Other groups are replaced.
        val merge = group == RideFeel.GROUP
        val e = if (merge) prefs.edit() else prefs.edit().clear()
        for (k in o.keys()) {
            val item = o.optJSONObject(k) ?: continue
            if (merge && prefs.contains(k)) continue
            when (item.optString("t")) {
                "s" -> e.putString(k, item.optString("v"))
                "i" -> e.putInt(k, item.optInt("v"))
                "l" -> e.putLong(k, item.optLong("v"))
                "b" -> e.putBoolean(k, item.optBoolean("v"))
                "f" -> e.putFloat(k, item.optDouble("v").toFloat())
            }
        }
        e.commit()
    }

    // --- Reading a backup (for the import) ---

    class Contents(val isBackup: Boolean, val settings: Map<String, String>, val goals: Map<String, Pair<Int, Int>> = emptyMap())

    /** A backup's goals tallies by ride name; bad entries are skipped. */
    private fun parseGoals(json: String): Map<String, Pair<Int, Int>> {
        val out = HashMap<String, Pair<Int, Int>>()
        val rides = try { JSONObject(json).getJSONObject("rides") } catch (_: Exception) { return out }
        for (name in rides.keys()) {
            val a = rides.optJSONArray(name) ?: continue
            val met = a.optInt(0, -1); val total = a.optInt(1, -1)
            if (total in 1..50 && met in 0..total && rideName("$RIDES$name.csv") != null) out[name] = met to total
        }
        return out
    }

    /** Ride name from an entry, or null if the entry isn't a plain ride file in rides/. */
    fun rideName(entry: String): String? {
        if (!entry.startsWith(RIDES) || !entry.endsWith(".csv")) return null
        val n = entry.removePrefix(RIDES).removeSuffix(".csv")
        if (n.isEmpty() || n.contains('/') || n.contains('\\') || n.startsWith(".")) return null
        return n
    }

    /**
     * Reads a ZIP in one pass: is it our backup, the (small) settings files, and each ride entry
     * handed to [onRide] as a reader (don't close it). Ride entries count only if it is a backup.
     */
    fun read(input: InputStream, onRide: (String, java.io.BufferedReader) -> Unit): Contents {
        var manifest = false
        val settings = mutableMapOf<String, String>()
        var goalsJson: String? = null
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                when {
                    e.isDirectory -> {}
                    e.name == MANIFEST || e.name == OLD_MANIFEST -> {
                        val o = try { JSONObject(readLimited(zip, 64 * 1024)) } catch (_: Exception) { null }
                        manifest = o?.optString("format").let { it == FORMAT || it == OLD_FORMAT }
                    }
                    rideName(e.name) != null -> try {
                        onRide(e.name, java.io.BufferedReader(java.io.InputStreamReader(LimitedStream(zip, MAX_ENTRY_BYTES))))
                    } catch (_: TooLarge) {}   // skip this ride, go on with the next entry
                    e.name == GOALS -> try { goalsJson = readLimited(zip, 4 * 1024 * 1024) } catch (_: TooLarge) {}
                    e.name.startsWith(SETTINGS) && e.name.endsWith(".json") -> {
                        val g = e.name.removePrefix(SETTINGS).removeSuffix(".json")
                        if (g in SETTING_GROUPS || g == SENSORS) try { settings[g] = readLimited(zip, 1024 * 1024) } catch (_: TooLarge) {}
                    }
                }
            }
        }
        return Contents(manifest, if (manifest) settings else emptyMap(),
            if (manifest) goalsJson?.let { parseGoals(it) }.orEmpty() else emptyMap())
    }

    private fun readLimited(zip: ZipInputStream, max: Int): String {
        val buf = java.io.ByteArrayOutputStream()
        val b = ByteArray(8192)
        while (true) {
            val n = zip.read(b); if (n < 0) break
            buf.write(b, 0, n)
            if (buf.size() > max) throw TooLarge()
        }
        return buf.toString(Charsets.UTF_8.name())
    }

    /** Goes through the ZIP once, handing each entry named in [wanted] to [use]. */
    fun eachEntry(input: InputStream, wanted: Set<String>, use: (String, InputStream) -> Unit) {
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: return
                if (e.name in wanted) use(e.name, LimitedStream(zip, MAX_ENTRY_BYTES))
            }
        }
    }

    class TooLarge : IllegalStateException("entry too large")

    /** Fails once more than [max] bytes come, so a hostile ZIP can't fill the phone. Exactly [max] is fine. */
    private class LimitedStream(private val inner: InputStream, private val max: Long) : InputStream() {
        private var count = 0L
        override fun read(): Int =
            inner.read().also { if (it >= 0 && ++count > max) throw TooLarge() }
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            inner.read(b, off, len).also { if (it > 0) { count += it; if (count > max) throw TooLarge() } }
    }

    /** The name the file really got (Android adds " (1)" if one with that name exists). */
    private fun nameOf(ctx: Context, uri: Uri, fallback: String): String = try {
        ctx.contentResolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: fallback
    } catch (_: Exception) { fallback }
}
