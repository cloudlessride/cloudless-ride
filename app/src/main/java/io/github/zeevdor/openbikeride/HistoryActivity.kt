package io.github.zeevdor.openbikeride

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.max

/** Progress across rides: optional long-ride goal, totals, records, km per week/month/year, every ride. */
class HistoryActivity : Activity() {

    private val dp by lazy { resources.displayMetrics.density }
    private lateinit var body: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Zones.load(this)
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(body)
            setOnApplyWindowInsetsListener { v, insets ->
                val b = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding((14 * dp).toInt(), b.top + (10 * dp).toInt(), (14 * dp).toInt(), b.bottom + (10 * dp).toInt())
                insets
            }
        }
        setContentView(scroll)
        text("Reading rides...", 15f)
        // Older ride files are summarised once, off the main thread.
        Thread {
            try { HistoryStore.backfill(this) } catch (_: Exception) {}
            val rides = try { HistoryStore.load(this) } catch (_: Exception) { emptyList() }
            runOnUiThread { if (!isFinishing && !isDestroyed) render(rides) }
        }.start()
    }

    private var showAll = false

    enum class Period(val title: String, val unit: String) { WEEKS("Weeks", "week"), MONTHS("Months", "month"), YEARS("Years", "year") }
    private var period = Period.WEEKS

    /** Long-ride goal: Off or a distance. */
    private fun chooseGoal() {
        val s = Plan.settings(this)
        val options = listOf<Int?>(null) + Plan.GOAL_CHOICES
        android.app.AlertDialog.Builder(this)
            .setTitle("Long-ride goal")
            .setItems(options.map { it?.let { km -> "$km km" + if (km == s.goalKm) "  \u2713" else "" }
                ?: ("Off: just record rides" + if (s.goalKm == null) "  \u2713" else "") }.toTypedArray()) { _, i ->
                Plan.save(this, s.copy(goalKm = options[i])); render(allRides)
            }
            .show()
    }

    /** How fast the long ride grows each week. */
    private fun choosePace() {
        val s = Plan.settings(this)
        val paces = Plan.Pace.values()
        android.app.AlertDialog.Builder(this)
            .setTitle("Build-up pace")
            .setItems(paces.map { it.label + if (it == s.pace) "  \u2713" else "" }.toTypedArray()) { _, i ->
                Plan.save(this, s.copy(pace = paces[i])); render(allRides)
            }
            .show()
    }
    /** Bike filter: null = all bikes, "" = rides from before bikes were recorded. */
    private var bikeFilter: String? = null
    private var allRides: List<RideStats> = emptyList()

    private fun bikeLabel(b: String?) = when (b) { null -> "All bikes"; "" -> "No bike recorded"; else -> b }

    private fun chooseBike() {
        val names = (BikeStore.all(this).map { it.csvName } + allRides.map { it.bike }).distinct()
            .sortedWith(compareBy({ it.isEmpty() }, { it.lowercase(Locale.getDefault()) }))
        val options = listOf<String?>(null) + names
        android.app.AlertDialog.Builder(this)
            .setTitle("Show rides of")
            .setItems(options.map { bikeLabel(it) }.toTypedArray()) { _, i ->
                bikeFilter = options[i]; showAll = false; render(allRides)
            }
            .show()
    }

    /** Pick ride files: this app's CSVs (for example from Downloads/RideCadence) and TCX files. */
    private fun pickRides() {
        val pick = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(android.content.Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(android.content.Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        @Suppress("DEPRECATION")
        startActivityForResult(pick, PICK_RIDES)
    }

    @Deprecated("Plain Activity result, no library needed")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK_RIDES || resultCode != RESULT_OK || data == null) return
        val uris = mutableListOf<android.net.Uri>()
        data.clipData?.let { c -> for (i in 0 until c.itemCount) uris.add(c.getItemAt(i).uri) }
        if (uris.isEmpty()) data.data?.let { uris.add(it) }
        body.removeAllViews()
        text("Reading ${uris.size} file(s)...", 15f)
        // 1. Scan the files (off the main thread)
        Thread {
            val scan = try { RideImporter.scan(this, uris) } catch (_: Exception) { null }
            val history = try { HistoryStore.load(this) } catch (_: Exception) { emptyList() }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (scan == null) { render(history); showImportResult("Couldn't read the files."); return@runOnUiThread }
                // 2. Ask about possible duplicates, then the bike, 3. then write
                resolveDuplicates(scan.candidates, history) { picked, duplicates ->
                    if (picked == null) { render(history); showImportResult("Import cancelled. Nothing was imported."); return@resolveDuplicates }
                    val accepted: List<RideImporter.Candidate> = picked
                    chooseImportBike(accepted) { bike ->
                        if (bike == null) { render(history); showImportResult("Import cancelled."); return@chooseImportBike }
                        // From a backup: settings and sensors, each only if chosen
                        chooseRestore(scan.backupSettings) { groups ->
                            if (groups == null) { render(history); showImportResult("Import cancelled. Nothing was imported."); return@chooseRestore }
                            // Nothing to write: report straight away.
                            if (accepted.isEmpty() && groups.isEmpty()) {
                                render(history); showImportResult(importMessage(scan, duplicates, RideImporter.Result(0, 0, 0, 0), groups))
                                return@chooseRestore
                            }
                            body.removeAllViews()
                            text(if (accepted.isEmpty()) "Restoring settings..." else "Importing ${accepted.size} ride(s)...", 15f)
                            Thread {
                                // Settings first, so the rides are summarised with the restored zones.
                                groups.forEach { g -> scan.backupSettings[g]?.let { json ->
                                    try { Backup.restoreGroup(this, g, json) } catch (_: Exception) {}
                                } }
                                Zones.load(this)
                                val r = try { RideImporter.write(this, accepted, bike) } catch (_: Exception) { null }
                                val rides = try { HistoryStore.load(this) } catch (_: Exception) { emptyList() }
                                runOnUiThread {
                                    if (isFinishing || isDestroyed) return@runOnUiThread
                                    render(rides)
                                    showImportResult(importMessage(scan, duplicates, r, groups))
                                }
                            }.start()
                        }
                    }
                }
            }
        }.start()
    }

    private fun importMessage(scan: RideImporter.Scan, duplicates: Int, r: RideImporter.Result?,
                              groups: List<String> = emptyList()): String {
        if (r == null) return "Import failed."
        val imported = r.tcx + r.csv
        val parts = mutableListOf<String>()
        if (r.tcx > 0) parts.add("${r.tcx} TCX")
        if (r.csv > 0) parts.add("${r.csv} CSV")
        val skipped = listOfNotNull(
            scan.notCycling.takeIf { it > 0 }?.let { "$it not cycling" },
            duplicates.takeIf { it > 0 }?.let { "$it duplicates" },
            scan.alreadyHere.takeIf { it > 0 }?.let { "$it already imported" },
            scan.notRides.takeIf { it > 0 }?.let { "$it not ride files" },
            scan.unreadable.takeIf { it > 0 }?.let { "$it unreadable" },
            scan.notBackup.takeIf { it > 0 }?.let { "$it ZIP not an Open Bike Ride backup" },
            scan.tooLong.takeIf { it > 0 }?.let { "$it longer than 48 hours (broken times or left recording)" },
            r.failed.takeIf { it > 0 }?.let { "$it couldn't be saved" })
        return "Imported $imported ride(s)" + (if (parts.isNotEmpty()) " (${parts.joinToString(", ")})" else "") + ".\n" +
            "Added to Progress: ${r.addedToProgress}." +
            (if (imported > r.addedToProgress) " Rides under a minute aren't listed." else "") +
            (if (skipped.isNotEmpty()) "\n\nSkipped: ${skipped.joinToString(", ")}." else "") +
            (if (groups.any { it != Backup.SENSORS }) "\n\nBikes and settings restored from the backup." else "") +
            (if (Backup.SENSORS in groups) "\nPaired sensors restored." else "")
    }

    private fun showImportResult(msg: String, title: String = "Import") {
        android.app.AlertDialog.Builder(this).setTitle(title).setMessage(msg).setPositiveButton("OK", null).show()
    }

    /**
     * For each ride that overlaps an existing one by more than half its time, ask.
     * "Skip all" / "Import all" answer the remaining ones in this import.
     * Back or "Cancel import" stops the whole import (done gets null): nothing is written.
     */
    private fun resolveDuplicates(cands: List<RideImporter.Candidate>, history: List<RideStats>,
                                  done: (List<RideImporter.Candidate>?, Int) -> Unit) {
        val accepted = mutableListOf<RideImporter.Candidate>()
        var duplicates = 0
        var all: Boolean? = null          // null = ask, true = import the rest, false = skip the rest
        fun step(i: Int) {
            if (isFinishing || isDestroyed) return
            var k = i
            while (k < cands.size) {
                val c = cands[k]
                val clash = RideImporter.duplicateOf(c, history, accepted)
                if (clash == null || all == true) { accepted.add(c); k++; continue }
                if (all == false) { duplicates++; k++; continue }
                val next = k + 1
                // A dialog can't show a message and a list together, so the choices are buttons in its own view.
                val pad = (20 * dp).toInt()
                val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, pad / 2) }
                box.addView(TextView(this).apply {
                    text = "The ride ${RideImporter.describe(c.startMs, c.distanceM)} overlaps $clash."
                    textSize = 16f; setPadding(0, 0, 0, (10 * dp).toInt())
                })
                val dialog = android.app.AlertDialog.Builder(this)
                    .setTitle("Possible duplicate")
                    .setView(ScrollView(this).apply { addView(box) })
                    .setOnCancelListener { done(null, duplicates) }   // Back = cancel the import
                    .create()
                dialog.setCanceledOnTouchOutside(false)   // a stray tap outside must not cancel the import
                var chosen = false                        // one answer only, even on a double tap
                fun choice(label: String, action: () -> Unit) = box.addView(android.widget.Button(this).apply {
                    text = label; isAllCaps = false
                    setOnClickListener {
                        if (chosen) return@setOnClickListener
                        chosen = true
                        dialog.setOnCancelListener(null); dialog.dismiss(); action()
                    }
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
                choice("Skip this one") { duplicates++; step(next) }
                choice("Import anyway") { accepted.add(c); step(next) }
                choice("Skip all remaining duplicates") { all = false; duplicates++; step(next) }
                choice("Import all remaining") { all = true; accepted.add(c); step(next) }
                choice("Cancel import") { done(null, duplicates) }
                dialog.show()
                return
            }
            done(accepted, duplicates)
        }
        step(0)
    }

    /**
     * A backup's settings and sensors: a question for each, if the backup has them.
     * done gets the groups to restore (empty = none), or null if the import was cancelled.
     */
    private fun chooseRestore(available: Map<String, String>, done: (List<String>?) -> Unit) {
        val settings = available.keys.filter { it in Backup.SETTING_GROUPS }
        val hasSensors = Backup.SENSORS in available
        fun askSensors(chosen: List<String>) {
            if (!hasSensors) { done(chosen); return }
            android.app.AlertDialog.Builder(this)
                .setTitle("Restore paired sensors?")
                .setMessage("The backup includes your paired sensors. Restoring them lets this phone connect " +
                    "without pairing again. It replaces any sensors paired here.")
                .setPositiveButton("Restore") { _, _ -> done(chosen + Backup.SENSORS) }
                .setNegativeButton("Skip") { _, _ -> done(chosen) }
                .setOnCancelListener { done(null) }
                .create().apply { setCanceledOnTouchOutside(false) }.show()
        }
        if (settings.isEmpty()) { askSensors(emptyList()); return }
        android.app.AlertDialog.Builder(this)
            .setTitle("Restore bikes and settings?")
            .setMessage("The backup includes your bikes, rider zones, tiles, goals and long-ride goal. " +
                "Restoring them replaces the ones on this phone.")
            .setPositiveButton("Restore") { _, _ -> askSensors(settings) }
            .setNegativeButton("Keep mine") { _, _ -> askSensors(emptyList()) }
            .setOnCancelListener { done(null) }
            .create().apply { setCanceledOnTouchOutside(false) }.show()
    }

    // --- Export ---

    private fun chooseExport() {
        val items = arrayOf("Backup (ZIP): to move to a new phone", "Rides table (CSV): for a spreadsheet or another app")
        android.app.AlertDialog.Builder(this)
            .setTitle("Export all rides")
            .setItems(items) { _, i -> if (i == 0) backupOptions() else runExport { Backup.exportTable(this) } }
            .show()
    }

    /** Options before the backup: settings (on) and paired sensors (off), with what they contain. */
    private fun backupOptions() {
        val pad = (20 * dp).toInt()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
        fun note(s: String) = box.addView(TextView(this).apply { text = s; textSize = 13f; setTextColor(Color.GRAY) })
        box.addView(android.widget.CheckBox(this).apply { text = "Rides (always)"; isChecked = true; isEnabled = false })
        val settings = android.widget.CheckBox(this).apply { text = "Bikes and settings"; isChecked = true }
        box.addView(settings)
        note("Bikes, rider zones, tiles, goals and long-ride goal.")
        val sensors = android.widget.CheckBox(this).apply { text = "Paired sensors"; isChecked = false }
        box.addView(sensors)
        note("Their Bluetooth addresses: handy when moving phones (no pairing again), but they identify your sensors.")
        note("\nThe backup holds your ride locations and heart rate. Share it only with people you trust.")
        android.app.AlertDialog.Builder(this)
            .setTitle("Backup")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Create backup") { _, _ ->
                val s = settings.isChecked; val x = sensors.isChecked
                runExport { Backup.exportZip(this, s, x) }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Runs an export off the main thread, then offers to share the file. */
    private fun runExport(make: () -> Backup.Saved) {
        val wait = android.app.AlertDialog.Builder(this).setMessage("Creating\u2026").setCancelable(false).show()
        Thread {
            val saved = try { make() } catch (_: Exception) { null }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                wait.dismiss()
                if (saved == null) { showImportResult("Export failed. Nothing was saved.", "Export"); return@runOnUiThread }
                android.app.AlertDialog.Builder(this)
                    .setTitle("Saved to Downloads")
                    .setMessage("${saved.fileName}\n${saved.rides} ride(s).")
                    .setPositiveButton("Share") { _, _ ->
                        val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                            type = if (saved.fileName.endsWith(".zip")) "application/zip" else "text/csv"
                            putExtra(android.content.Intent.EXTRA_STREAM, saved.uri)
                            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        startActivity(android.content.Intent.createChooser(send, "Share"))
                    }
                    .setNegativeButton("Done", null)
                    .show()
            }
        }.start()
    }

    /** Which bike the imported TCX rides were on (CSV files keep their own). null = cancelled. */
    private fun chooseImportBike(accepted: List<RideImporter.Candidate>, done: (String?) -> Unit) {
        if (accepted.none { it.isTcx }) { done(""); return }
        val bikes = BikeStore.all(this)
        val items = bikes.map { it.name } + "No bike recorded"
        android.app.AlertDialog.Builder(this)
            .setTitle("Bike for ${accepted.count { it.isTcx }} TCX ride(s)")
            .setItems(items.toTypedArray()) { _, i -> done(if (i < bikes.size) bikes[i].csvName else "") }
            .setNegativeButton("Cancel import") { _, _ -> done(null) }
            .setOnCancelListener { done(null) }   // Back = cancel the import
            .create()
            .apply { setCanceledOnTouchOutside(false) }   // only Back or "Cancel import" cancel
            .show()
    }

    private fun text(s: String, size: Float, color: Int = Color.WHITE, bold: Boolean = false, mono: Boolean = false,
                     into: LinearLayout = body) =
        TextView(this).apply {
            text = s; textSize = size; setTextColor(color)
            typeface = when {
                mono && bold -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                mono -> Typeface.MONOSPACE
                bold -> Typeface.DEFAULT_BOLD
                else -> Typeface.DEFAULT
            }
            fontFeatureSettings = "tnum"
            setPadding(0, (4 * dp).toInt(), 0, (4 * dp).toInt())
            into.addView(this)
        }

    private fun render(everyRide: List<RideStats>) {
        allRides = everyRide
        val rides = bikeFilter?.let { f -> everyRide.filter { it.bike == f } } ?: everyRide
        body.removeAllViews()
        val now = System.currentTimeMillis()
        text("\u2190 Back", 17f, Color.LTGRAY).apply {
            setPadding(0, (6 * dp).toInt(), (24 * dp).toInt(), (10 * dp).toInt())
            setOnClickListener { finish() }
        }
        text("PROGRESS", 22f, bold = true)
        text(AppInfo.version(this), 12f, Color.GRAY)
        text("Import rides from files (CSV, TCX or backup ZIP)", 15f, Zones.BLUE).apply {
            setPadding(0, (8 * dp).toInt(), 0, (8 * dp).toInt())
            setOnClickListener { pickRides() }
        }
        text("Export all rides (backup or table)", 15f, Zones.BLUE).apply {
            setPadding(0, (4 * dp).toInt(), 0, (8 * dp).toInt())
            setOnClickListener { chooseExport() }
        }
        // Bike filter, once there is more than one bike (or rides from more than one)
        val bikeCount = (BikeStore.all(this).map { it.csvName } + everyRide.map { it.bike }).distinct().size
        if (bikeCount > 1 || bikeFilter != null) {
            text("Bike: ${bikeLabel(bikeFilter)}  \u25BE", 16f, Zones.BLUE, bold = true).apply {
                setPadding(0, (8 * dp).toInt(), 0, (8 * dp).toInt())
                setOnClickListener { chooseBike() }
            }
        }

        // Long-ride goal (optional), shown even before the first ride so it can be set or turned off.
        val settings = Plan.settings(this)
        val goal = settings.goalKm
        text("\nLONG-RIDE GOAL", 15f, Color.GRAY, bold = true)
        text((settings.goalKm?.let { "$it km" } ?: "Off") + "  \u25BE", 17f, Zones.BLUE, bold = true).apply {
            setPadding(0, (6 * dp).toInt(), 0, (6 * dp).toInt())
            setOnClickListener { chooseGoal() }
        }
        if (goal == null) {
            text("No goal: rides are recorded and totalled below. Set one any time.", 14f, Color.LTGRAY)
        } else {
            text("Build-up: ${settings.pace.label}  \u25BE", 16f, Zones.BLUE).apply {
                setPadding(0, (6 * dp).toInt(), 0, (6 * dp).toInt())
                setOnClickListener { choosePace() }
            }
            // The plan always uses all rides (every bike), so it matches the ride screen.
            val longestRecent = Plan.recentLongestKm(everyRide, now)
            val next = Plan.next(everyRide, now, settings)!!
            val weeks = Plan.weeksToGoal(everyRide, now, settings)!!
            text(String.format(Locale.US, "Longest ride, last 2 weeks: %.1f km%s", longestRecent,
                if (bikeFilter != null) " (all bikes)" else ""), 17f)
            when {
                next.reached -> text("Goal distance reached. Keep riding it comfortably.", 17f, bold = true)
                next.easyWeek -> {
                    text("This week's long ride: ${next.km} km", 17f, bold = true)
                    text("An easy week (every 4th): shorter, to recover.", 15f, Color.LTGRAY)
                }
                else -> text("This week's long ride: ${next.km} km", 17f, bold = true)
            }
            if (weeks > 0) text("About $weeks weeks to go, with an easy week every 4th.", 15f, Color.LTGRAY)
            text("It builds on what you actually rode: a missed week just means the target waits. " +
                "A rough guide, not medical or coaching advice. Ease off if rides feel too hard.", 13f, Color.GRAY)
        }

        if (rides.isEmpty()) {
            text(if (bikeFilter != null) "No rides on this bike yet."
                 else "No complete rides yet. After your next ride, it shows up here.", 16f)
            return
        }

        // Totals: this week, month, year, all time
        val zone = ZoneId.systemDefault()
        fun dateOf(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
        val today = dateOf(now)
        val weekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        fun totalRow(label: String, rs: List<RideStats>): String {
            val secs = rs.sumOf { it.seconds }
            return String.format(Locale.US, "%-10s %7.1f %5d %4d:%02d %6.0f",
                label, rs.sumOf { it.distanceM } / 1000, rs.size, secs / 3600, (secs / 60) % 60, rs.sumOf { it.climbM })
        }
        text("\nTOTALS", 15f, Color.GRAY, bold = true)
        text(String.format(Locale.US, "%-10s %7s %5s %7s %6s", "", "KM", "RIDES", "TIME", "CLIMB"), 13f, Color.GRAY, bold = true, mono = true)
        text(totalRow("This week", rides.filter { !dateOf(it.startMs).isBefore(weekStart) }), 13f, mono = true)
        text(totalRow("This month", rides.filter { dateOf(it.startMs).let { d -> d.year == today.year && d.month == today.month } }), 13f, mono = true)
        text(totalRow("This year", rides.filter { dateOf(it.startMs).year == today.year }), 13f, mono = true)
        text(totalRow("All time", rides), 13f, mono = true)

        // Records
        val rdf = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.getDefault())
        fun on(r: RideStats) = dateOf(r.startMs).format(rdf)
        text("\nRECORDS", 15f, Color.GRAY, bold = true)
        rides.maxByOrNull { it.distanceM }?.let { text(String.format(Locale.US, "Longest ride: %.1f km, %s", it.distanceM / 1000, on(it)), 15f) }
        rides.maxByOrNull { it.climbM }?.takeIf { it.climbM >= 1 }?.let { text(String.format(Locale.US, "Most climb: %.0f m, %s", it.climbM, on(it)), 15f) }
        rides.maxByOrNull { it.seconds }?.let { text(String.format(Locale.US, "Longest time: %d:%02d, %s", it.seconds / 3600, (it.seconds / 60) % 60, on(it)), 15f) }

        // Chart and table by week, month or year
        val periods: List<LocalDate>
        val keyOf: (LocalDate) -> LocalDate
        val labelFmt: DateTimeFormatter
        when (period) {
            Period.WEEKS -> {
                keyOf = { it.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) }
                periods = (7 downTo 0).map { weekStart.minusWeeks(it.toLong()) }
                labelFmt = DateTimeFormatter.ofPattern("d/M")
            }
            Period.MONTHS -> {
                keyOf = { it.withDayOfMonth(1) }
                periods = (11 downTo 0).map { today.withDayOfMonth(1).minusMonths(it.toLong()) }
                labelFmt = DateTimeFormatter.ofPattern("MMM", Locale.getDefault())
            }
            Period.YEARS -> {
                keyOf = { it.withDayOfYear(1) }
                val firstYear = rides.minOf { dateOf(it.startMs).year }
                val from = maxOf(firstYear, today.year - 5)
                periods = (from..today.year).map { LocalDate.of(it, 1, 1) }
                labelFmt = DateTimeFormatter.ofPattern("yyyy")
            }
        }
        val byPeriod = rides.groupBy { keyOf(dateOf(it.startMs)) }
        val bars = periods.map { key ->
            val rs = byPeriod[key].orEmpty()
            WeekBar(key.format(labelFmt), rs.sumOf { it.distanceM } / 1000, rs.maxOfOrNull { it.distanceM / 1000 } ?: 0.0)
        }
        text("\nKM PER ${period.unit.uppercase(Locale.US)}", 15f, Color.GRAY, bold = true)
        // Period switch: the selected one in white, the others tappable in blue
        val switch = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (p in Period.values()) {
            switch.addView(TextView(this).apply {
                text = p.title; textSize = 15f
                setTextColor(if (p == period) Color.WHITE else Zones.BLUE)
                if (p == period) typeface = Typeface.DEFAULT_BOLD
                setPadding(0, (6 * dp).toInt(), (22 * dp).toInt(), (6 * dp).toInt())
                if (p != period) setOnClickListener { period = p; render(everyRide) }
            })
        }
        body.addView(switch)
        text("Bar: total for the ${period.unit}.  Dot: longest single ride.", 13f, Color.GRAY)
        body.addView(WeekChart(this, bars, if (period == Period.YEARS) null else goal), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (190 * dp).toInt()))

        // Table: the two things to improve, cadence and heart rate zone
        text("\n" + String.format(Locale.US, "%-6s %6s  %8s  %7s", period.unit.uppercase(Locale.US), "KM", "CADENCE", "HR ZONE"), 13f, Color.GRAY, bold = true, mono = true)
        for (key in periods.reversed()) {
            val rs = byPeriod[key].orEmpty()
            if (rs.isEmpty()) continue
            val km = rs.sumOf { it.distanceM } / 1000
            val cadCount = rs.sumOf { it.cadCount }
            val cad = if (cadCount > 0) (rs.sumOf { it.cadSum } / cadCount).toString() else "--"
            val hrCount = rs.sumOf { it.hrCount }
            val hrIn = if (hrCount > 0) "${rs.sumOf { it.hrIn } * 100 / hrCount}%" else "--"
            text(String.format(Locale.US, "%-6s %6.1f  %4s rpm  %7s", key.format(labelFmt), km, cad, hrIn), 13f, mono = true)
        }

        // Every ride, newest first
        text("\nRIDES", 15f, Color.GRAY, bold = true)
        val df = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", Locale.getDefault())
        val newestFirst = rides.reversed()
        val shown = if (showAll) newestFirst else newestFirst.take(15)
        for (r in shown) {
            val date = Instant.ofEpochMilli(r.startMs).atZone(zone).format(df)
            val h = r.seconds / 3600; val m = (r.seconds / 60) % 60
            // The whole ride entry is one tap target that opens its visual summary.
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                isClickable = true
                setPadding(0, (6 * dp).toInt(), 0, (6 * dp).toInt())
                setOnClickListener {
                    startActivity(android.content.Intent(this@HistoryActivity, RideDetailActivity::class.java)
                        .putExtra(RideDetailActivity.EXTRA_NAME, r.name))
                }
            }
            body.addView(item)
            val bikeTag = if (bikeCount > 1 && bikeFilter == null && r.bike.isNotEmpty()) "  \u00B7  ${r.bike}" else ""
            text("$date$bikeTag  \u203A", 15f, bold = true, into = item)
            text(String.format(Locale.US, "%.1f km  %d:%02d  %.1f km/h  climb %.0f m",
                r.distanceM / 1000, h, m, r.avgSpeedKmh, r.climbM), 15f, Color.LTGRAY, into = item)
            val hr = r.hrAvg?.let { "HR $it (in zone ${r.pct(r.hrIn, r.hrCount)}%)" } ?: "HR --"
            val cad = r.cadAvg?.let { "cadence $it (in range ${r.pct(r.cadIn, r.cadCount)}%)" } ?: "cadence --"
            text("$hr   $cad", 15f, Color.LTGRAY, into = item)
            if (r.goalsTotal > 0) {
                val all = r.goalsMet == r.goalsTotal
                text("Goals met ${r.goalsMet} of ${r.goalsTotal}${if (all) "  \u2713" else ""}", 15f,
                    if (all) Color.rgb(76, 175, 80) else Zones.AMBER, into = item)
            }
        }
        if (newestFirst.size > shown.size) {
            text("Show all ${newestFirst.size} rides", 16f, Zones.BLUE).apply {
                setPadding(0, (10 * dp).toInt(), 0, (20 * dp).toInt())
                setOnClickListener { showAll = true; render(everyRide) }
            }
        }
    }
}

/** Shared by the import picker in HistoryActivity. */
private const val PICK_RIDES = 21

data class WeekBar(val label: String, val totalKm: Double, val longestKm: Double)

/** Simple bar chart: one bar per week, a dot for the longest ride, a line at the goal. */
class WeekChart(ctx: Context, private val bars: List<WeekBar>, private val goalKm: Int?) : View(ctx) {
    private val dp = resources.displayMetrics.density
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(138, 180, 248) }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val goal = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Zones.AMBER; strokeWidth = 1 * dp; alpha = 180
    }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(170, 170, 170); textSize = 11 * dp; textAlign = Paint.Align.CENTER
        fontFeatureSettings = "tnum"
    }

    override fun onDraw(c: Canvas) {
        val top = 16 * dp; val bottom = height - 18 * dp
        val maxKm = max(max((goalKm ?: 0).toDouble(), bars.maxOfOrNull { it.totalKm } ?: 0.0), 10.0) * 1.05
        fun y(km: Double) = (bottom - (bottom - top) * (km / maxKm)).toFloat()
        val slot = width.toFloat() / bars.size
        // Goal line, for the longest-ride dots, only with a long-ride goal
        goalKm?.let { g ->
            val gy = y(g.toDouble())
            if (gy > bottom - 16 * dp) return@let   // too close to the axis next to big totals
            c.drawLine(0f, gy, width.toFloat(), gy, goal)
            txt.textAlign = Paint.Align.LEFT
            c.drawText("goal $g km", 2 * dp, gy - 4 * dp, txt)
            txt.textAlign = Paint.Align.CENTER
        }
        bars.forEachIndexed { i, b ->
            val cx = slot * i + slot / 2
            val bw = kotlin.math.min(slot * 0.55f, 44 * dp)   // one or two years: keep bars narrow
            if (b.totalKm > 0) {
                c.drawRoundRect(cx - bw / 2, y(b.totalKm), cx + bw / 2, bottom, 3 * dp, 3 * dp, bar)
                c.drawText(String.format(Locale.US, "%.0f", b.totalKm), cx, y(b.totalKm) - 4 * dp, txt)
                // Black ring keeps the dot visible when it sits on the bar's top edge.
                c.drawCircle(cx, y(b.longestKm), 5.5f * dp, ring)
                c.drawCircle(cx, y(b.longestKm), 3.5f * dp, dot)
            }
            c.drawText(b.label, cx, height - 4 * dp, txt)
        }
    }
}
