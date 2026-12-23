package io.github.cloudlessride

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.OutputStreamWriter
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Brings rides from files into Downloads/CloudlessRide, so Progress and the ride summaries
 * can use them: this app's own CSV files (for example from the earlier RideCadence app)
 * and TCX files (for example exported from Google Health). Originals stay where they are.
 *
 * In three steps, so questions can be asked in between: scan the picked files, let the
 * screen ask about possible duplicates and the bike, then write the accepted rides.
 * Imported rides are not written to Health Connect.
 */
object RideImporter {

    /** A ride found in a picked file, not yet imported. */
    class Candidate(val uri: Uri, val name: String, val startMs: Long, val seconds: Long, val distanceM: Double,
                    val tcx: Tcx.Activity?, val zipEntry: String? = null) {
        val isTcx get() = tcx != null
        val endMs get() = startMs + seconds * 1000
    }

    class Scan(val candidates: List<Candidate>, val alreadyHere: Int, val notRides: Int,
               val notCycling: Int, val unreadable: Int, val tooLong: Int,
               val notBackup: Int = 0, val backupSettings: Map<String, String> = emptyMap(),
               val backupGoals: Map<String, Pair<Int, Int>> = emptyMap())

    class Result(val tcx: Int, val csv: Int, val failed: Int, val addedToProgress: Int)

    private val nameTime = DateTimeFormatter.ofPattern("yyyyMMdd_HHmm")

    fun scan(ctx: Context, uris: List<Uri>): Scan {
        val out = mutableListOf<Candidate>()
        var alreadyHere = 0; var notRides = 0; var notCycling = 0; var unreadable = 0; var tooLong = 0
        var notBackup = 0
        val settings = mutableMapOf<String, String>()
        val goals = mutableMapOf<String, Pair<Int, Int>>()
        val resolver = ctx.contentResolver
        val names = mutableSetOf<String>()
        for (uri in uris) {
            val file = displayName(ctx, uri)
            val lower = file?.lowercase(Locale.US)
            when {
                lower == null -> notRides++
                lower.endsWith(".tcx") -> {
                    val acts = try { resolver.openInputStream(uri)?.use { Tcx.parse(it) } }
                               catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
                    if (acts == null) { unreadable++; continue }
                    if (acts.isEmpty()) { notRides++; continue }
                    acts.forEachIndexed { i, a ->
                        if (!a.isCycling) { notCycling++; return@forEachIndexed }
                        if (a.tooLong) { tooLong++; return@forEachIndexed }
                        val base = "ride_" + Instant.ofEpochMilli(a.startMs).atZone(ZoneId.systemDefault()).format(nameTime) + "_tcx"
                        val name = if (acts.size > 1) "${base}_${i + 1}" else base
                        if (name in names || exists(ctx, "$name.csv")) { alreadyHere++; return@forEachIndexed }
                        names.add(name)
                        out.add(Candidate(uri, name, a.startMs, a.seconds, a.distanceM, a))
                    }
                }
                lower.endsWith(".zip") -> {
                    // Only this app's own backup is read (other ZIPs, such as Google Takeout: later).
                    val found = mutableListOf<Candidate>()
                    val contents = try {
                        resolver.openInputStream(uri)?.use { input ->
                            Backup.read(input) { entry, reader ->
                                val name = Backup.rideName(entry) ?: return@read
                                csvSpan(uri, name, reader)?.let { c ->
                                    found.add(Candidate(uri, name, c.startMs, c.seconds, c.distanceM, null, entry))
                                }
                            }
                        }
                    } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
                    when {
                        contents == null -> unreadable++
                        !contents.isBackup -> notBackup++
                        else -> {
                            settings.putAll(contents.settings)
                            goals.putAll(contents.goals)
                            for (c in found) {
                                if (c.name in names || exists(ctx, "${c.name}.csv")) { alreadyHere++; continue }
                                names.add(c.name); out.add(c)
                            }
                        }
                    }
                }
                lower.endsWith(".csv") && !lower.contains("_debug") -> {
                    val name = file.orEmpty().dropLast(4)   // without ".csv"
                    if (name in names || exists(ctx, "$name.csv")) { alreadyHere++; continue }
                    val c = try { resolver.openInputStream(uri)?.bufferedReader()?.use { csvSpan(uri, name, it) } } catch (_: Exception) { null }
                    when (c) {
                        null -> notRides++
                        else -> { names.add(name); out.add(c) }
                    }
                }
                else -> notRides++
            }
        }
        return Scan(out.sortedBy { it.startMs }, alreadyHere, notRides, notCycling, unreadable, tooLong, notBackup, settings, goals)
    }

    /** Start, length and distance of one of this app's ride files, read line by line. */
    private fun csvSpan(uri: Uri, name: String, r: java.io.BufferedReader): Candidate? {
        val header = r.readLine() ?: return null
        if (!header.startsWith(RIDE_HEADER)) return null
        var start: Long? = null; var lastEl = 0L; var lastD = 0.0
        while (true) {
            val f = (r.readLine() ?: break).split(',')
            if (f.size < 9) continue
            if (start == null) start = try { Instant.parse(f[0]).toEpochMilli() } catch (_: Exception) { null }
            f[1].toLongOrNull()?.let { lastEl = it }
            f[6].toDoubleOrNull()?.let { lastD = it }
        }
        return Candidate(uri, name, start ?: return null, lastEl, lastD, null)
    }

    /** Describes the existing (or already accepted) ride this one overlaps by more than half its time, or null. */
    fun duplicateOf(c: Candidate, history: List<RideStats>, accepted: List<Candidate>): String? {
        fun overlaps(s: Long, e: Long): Boolean {
            val o = minOf(e, c.endMs) - maxOf(s, c.startMs)
            return o > 0 && o > (c.endMs - c.startMs) / 2
        }
        history.firstOrNull { overlaps(it.startMs, it.startMs + it.seconds * 1000) }?.let {
            return "your ride ${describe(it.startMs, it.distanceM)}"
        }
        accepted.firstOrNull { overlaps(it.startMs, it.endMs) }?.let {
            return "another file in this import (${describe(it.startMs, it.distanceM)})"
        }
        return null
    }

    fun describe(startMs: Long, distanceM: Double): String =
        Instant.ofEpochMilli(startMs).atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("EEE d MMM yyyy, HH:mm", Locale.getDefault())) +
            ", " + Units.dist1(distanceM)

    /** Write the accepted rides. bike: for TCX rides (CSV files keep their own); "" = no bike recorded. */
    fun write(ctx: Context, accepted: List<Candidate>, bike: String): Result {
        val resolver = ctx.contentResolver
        val before = try { HistoryStore.load(ctx).size } catch (_: Exception) { 0 }
        var tcx = 0; var csv = 0; var failed = 0
        // Rides from a backup: one pass through each ZIP.
        for ((zipUri, fromZip) in accepted.filter { it.zipEntry != null }.groupBy { it.uri }) {
            val byEntry = fromZip.associateBy { it.zipEntry!! }
            val written = mutableSetOf<String>()
            try {
                resolver.openInputStream(zipUri)?.use { input ->
                    Backup.eachEntry(input, byEntry.keys) { entry, data ->
                        if (entry in written) return@eachEntry   // a repeated entry name: write the ride once
                        val c = byEntry.getValue(entry)
                        if (saveRide(ctx, c.name) { o -> data.copyTo(o) }) { csv++; written.add(entry) }
                    }
                }
            } catch (_: Exception) {}
            failed += byEntry.size - written.size
        }
        for (c in accepted.filter { it.zipEntry == null }) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, "${c.name}.csv")
                put(MediaStore.Downloads.MIME_TYPE, "text/csv")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/CloudlessRide")
            }
            val target = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (target == null) { failed++; continue }
            // If anything goes wrong, remove the partial file.
            val ok = try {
                val output = resolver.openOutputStream(target) ?: throw IllegalStateException("no output")
                val a = c.tcx
                if (a != null) {
                    OutputStreamWriter(output).buffered(64 * 1024).use { Tcx.writeCsv(a, bike, it) }
                } else {
                    val input = resolver.openInputStream(c.uri) ?: run { output.close(); throw IllegalStateException("no input") }
                    input.use { i -> output.use { o -> i.copyTo(o) } }
                }
                true
            } catch (_: Exception) { false }
            if (ok) { if (c.isTcx) tcx++ else csv++ } else { failed++; resolver.delete(target, null, null) }
        }
        // Add the new files to the history used by Progress.
        try { HistoryStore.backfill(ctx) } catch (_: Exception) {}
        val after = try { HistoryStore.load(ctx).size } catch (_: Exception) { before }
        return Result(tcx, csv, failed, after - before)
    }

    /** A new ride file in Downloads/CloudlessRide, written by [write]; removed again if writing fails. */
    private fun saveRide(ctx: Context, name: String, write: (java.io.OutputStream) -> Unit): Boolean {
        val resolver = ctx.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "$name.csv")
            put(MediaStore.Downloads.MIME_TYPE, "text/csv")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/CloudlessRide")
        }
        val target = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return false
        val ok = try {
            (resolver.openOutputStream(target) ?: throw IllegalStateException("no output")).use { write(it) }
            true
        } catch (_: Exception) { false }
        if (!ok) resolver.delete(target, null, null)
        return ok
    }

    private fun displayName(ctx: Context, uri: Uri): String? = try {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (_: Exception) { null }

    /** A ride file of that name that this app already has in Downloads/CloudlessRide. */
    private fun exists(ctx: Context, fileName: String): Boolean =
        ctx.contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Downloads._ID),
            "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} = ?",
            arrayOf(fileName, Environment.DIRECTORY_DOWNLOADS + "/CloudlessRide/"), null)?.use { it.count > 0 } ?: false
}
