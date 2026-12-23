package io.github.cloudlessride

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
        Units.load(this)
        body = Ui.screen(this, "Progress") { progressInfo() }
        text("Reading rides...", 15f)
        // Draw at once from what the app knows, then look for new or changed ride files (each read once)
        // and redraw only if that found any.
        Thread {
            val known = try { HistoryStore.load(this) } catch (_: Exception) { emptyList() }
            runOnUiThread { if (!isFinishing && !isDestroyed) render(known) }
            val added = try { HistoryStore.backfill(this) } catch (_: Exception) { 0 }
            if (added > 0) {
                val rides = try { HistoryStore.load(this) } catch (_: Exception) { known }
                runOnUiThread { if (!isFinishing && !isDestroyed) render(rides) }
            }
        }.start()
    }


    enum class Period(val title: String, val unit: String) { WEEKS("Weeks", "week"), MONTHS("Months", "month"), YEARS("Years", "year") }
    private var period = Period.WEEKS

    /** Long-ride goal: Off or a distance. */
    private fun chooseGoal() {
        val s = Plan.settings(this)
        val options = listOf<Int?>(null) + Plan.goalChoicesKm()
        android.app.AlertDialog.Builder(this)
            .setTitle("Long-ride goal")
            // Compared as shown, so 65 km (40 mi) stays ticked at "40 mi" in miles
            .setItems(options.map { it?.let { km -> Units.kmText(km) + if (Units.kmToShown(km) == s.goalKm?.let(Units::kmToShown)) "  \u2713" else "" }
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
                bikeFilter = options[i]; render(allRides)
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
                            if (accepted.isEmpty() && groups.isEmpty() && scan.backupGoals.isEmpty()) {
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
                                Units.load(this)   // a restored backup may switch units
                                val r = try { RideImporter.write(this, accepted, bike) } catch (_: Exception) { null }
                                // Then the goals tallies from the backup (rides just added, or already here without one)
                                val goalsBack = try { HistoryStore.restoreGoals(this, scan.backupGoals) } catch (_: Exception) { 0 }
                                val rides = try { HistoryStore.load(this) } catch (_: Exception) { emptyList() }
                                runOnUiThread {
                                    if (isFinishing || isDestroyed) return@runOnUiThread
                                    render(rides)
                                    showImportResult(importMessage(scan, duplicates, r, groups, goalsBack))
                                }
                            }.start()
                        }
                    }
                }
            }
        }.start()
    }

    private fun importMessage(scan: RideImporter.Scan, duplicates: Int, r: RideImporter.Result?,
                              groups: List<String> = emptyList(), goalsBack: Int = 0): String {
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
            scan.notBackup.takeIf { it > 0 }?.let { "$it ZIP not a Cloudless Ride backup" },
            scan.tooLong.takeIf { it > 0 }?.let { "$it longer than 48 hours (broken times or left recording)" },
            r.failed.takeIf { it > 0 }?.let { "$it couldn't be saved" })
        return "Imported $imported ride(s)" + (if (parts.isNotEmpty()) " (${parts.joinToString(", ")})" else "") + ".\n" +
            "Added to Progress: ${r.addedToProgress}." +
            (if (imported > r.addedToProgress) " Rides under a minute aren't listed." else "") +
            (if (skipped.isNotEmpty()) "\n\nSkipped: ${skipped.joinToString(", ")}." else "") +
            (if (groups.any { it != Backup.SENSORS }) "\n\nBikes and settings restored from the backup." else "") +
            (if (Backup.SENSORS in groups) "\nPaired sensors restored." else "") +
            (if (goalsBack > 0) "\nGoals results restored for $goalsBack ride(s)." else "")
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
            .setMessage("The backup includes your bikes, rider zones, tiles, goals, long-ride goal and how rides felt. " +
                "Restoring them replaces the ones on this phone; how rides felt is added to what's already here.")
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

        // Controls: bike filter (once there is more than one bike), import, export
        val bikeCount = (BikeStore.all(this).map { it.csvName } + everyRide.map { it.bike }).distinct().size
        val controls = mutableListOf<View>()
        if (bikeCount > 1 || bikeFilter != null) controls.add(Ui.pill(this, bikeLabel(bikeFilter)) { chooseBike() })
        controls.add(Ui.pill(this, "Import", "\u203A") { pickRides() })
        controls.add(Ui.pill(this, "Export", "\u25BE") { chooseExport() })
        body.addView(Ui.pillRow(this, controls))

        // Long-ride goal (optional), shown even before the first ride so it can be set or turned off.
        val settings = Plan.settings(this)
        val goal = settings.goalKm
        body.addView(Ui.section(this, "Long-ride goal"))
        val goalCard = Ui.card(this)
        body.addView(goalCard, Ui.cardParams(this, 4))
        val goalPills = mutableListOf<View>(Ui.pill(this, goal?.let { Units.kmText(it) } ?: "Off") { chooseGoal() })
        if (goal != null) goalPills.add(Ui.pill(this, settings.pace.label.removeSuffix(" a week")) { choosePace() })
        goalCard.addView(Ui.pillRow(this, goalPills))
        if (goal == null) {
            goalCard.addView(Ui.text(this, "Off: rides are recorded and totalled below.", 14f, Ui.QUIET).apply { setPadding(0, (10 * dp).toInt(), 0, 0) })
        } else {
            // The plan always uses all rides (every bike), so it matches the ride screen.
            val longestRecent = Plan.recentLongestKm(everyRide, now)
            val next = Plan.next(everyRide, now, settings)!!
            val weeks = Plan.weeksToGoal(everyRide, now, settings)!!
            val headline = when {
                next.reached -> "Goal distance reached"
                next.easyWeek -> "This week: ${Units.kmText(next.km)}, easy week"
                else -> "This week: ${Units.kmText(next.km)}"
            }
            goalCard.addView(Ui.text(this, headline, 20f, bold = true).apply { setPadding(0, (12 * dp).toInt(), 0, (8 * dp).toInt()) })
            goalCard.addView(GoalBar(this, goal, longestRecent, next.km),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (14 * dp).toInt()))
            goalCard.addView(Ui.text(this, String.format(Locale.US, "Longest, last 2 weeks: %s%s", Units.distKm1(longestRecent),
                if (bikeFilter != null) " (all bikes)" else "") + if (weeks > 0) "   \u00B7   about $weeks weeks to go" else "",
                13f, Ui.QUIET).apply { setPadding(0, (8 * dp).toInt(), 0, 0) })
        }

        if (rides.isEmpty()) {
            body.addView(Ui.text(this, if (bikeFilter != null) "No rides on this bike yet."
                 else "No complete rides yet. After your next ride, it shows up here.", 16f).apply {
                setPadding(0, (16 * dp).toInt(), 0, 0) })
            return
        }

        // Totals: this week, month, year, all time, as four cards
        val zone = ZoneId.systemDefault()
        fun dateOf(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
        val today = dateOf(now)
        val weekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        fun hm(s: Long) = String.format(Locale.US, "%d:%02d h", s / 3600, (s / 60) % 60)   // hours:minutes
        fun totalCard(label: String, rs: List<RideStats>): View = Ui.card(this).apply {
            val distM = rs.sumOf { it.distanceM }
            val climb = rs.sumOf { it.climbM }
            addView(Ui.text(context, label, 12f, Ui.QUIET, bold = true))
            addView(Ui.text(context, Units.dist1(distM), 24f, bold = true))
            addView(Ui.text(context, String.format(Locale.US, "%d ride%s \u00B7 %s \u00B7 %s", rs.size,
                if (rs.size == 1) "" else "s", hm(rs.sumOf { it.seconds }), Units.height0(climb)), 13f, Ui.SOFT))
            contentDescription = String.format(Locale.US, "%s: %s, %d %s, %s, %s climbed",
                label, Units.dist1(distM), rs.size, if (rs.size == 1) "ride" else "rides", hm(rs.sumOf { it.seconds }), Units.height0(climb))
            isScreenReaderFocusable = true   // read as one unit
        }
        body.addView(Ui.section(this, "Totals"))
        val totals = listOf(
            totalCard("This week", rides.filter { !dateOf(it.startMs).isBefore(weekStart) }),
            totalCard("This month", rides.filter { dateOf(it.startMs).let { d -> d.year == today.year && d.month == today.month } }),
            totalCard("This year", rides.filter { dateOf(it.startMs).year == today.year }),
            totalCard("All time", rides))
        for (pair in totals.chunked(2)) {
            body.addView(LinearLayout(this).apply {
                pair.forEachIndexed { i, v ->
                    addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                        if (i == 0) rightMargin = (4 * dp).toInt() else leftMargin = (4 * dp).toInt()
                    })
                }
            }, Ui.cardParams(this, 8))
        }

        // Records, one card
        val rdf = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.getDefault())
        fun on(r: RideStats) = dateOf(r.startMs).format(rdf)
        body.addView(Ui.section(this, "Records"))
        val rec = Ui.card(this)
        rec.addView(Ui.pillRow(this, listOf(Ui.pill(this, "Choose records") { chooseRecords() })))
        // A record opens the ride that set it, or the numbers of its week, month or streak
        fun record(label: String, value: String, date: String, opens: String, onClick: () -> Unit) {
            rec.addView(LinearLayout(this).apply {
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(0, (4 * dp).toInt(), 0, (4 * dp).toInt())
                minimumHeight = (48 * dp).toInt()
                isClickable = true
                setOnClickListener { onClick() }
                addView(Ui.text(context, label, 14f, Ui.SOFT), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL; gravity = android.view.Gravity.END
                    addView(Ui.text(context, value, 17f, bold = true).apply { gravity = android.view.Gravity.END })
                    addView(Ui.text(context, date, 12f, Ui.QUIET).apply { gravity = android.view.Gravity.END })
                })
                addView(Ui.text(context, "\u203A", 18f, Ui.QUIET).apply { setPadding((10 * dp).toInt(), 0, 0, 0) })
                contentDescription = "$label $value, $date. $opens"
                isScreenReaderFocusable = true
            })
        }
        fun ride(label: String, value: String, r: RideStats) = record(label, value, on(r), "Opens the ride.") {
            startActivity(android.content.Intent(this@HistoryActivity, RideDetailActivity::class.java)
                .putExtra(RideDetailActivity.EXTRA_NAME, r.name))
        }
        fun weekOf(d: LocalDate): LocalDate = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val chosen = RecordStore.chosen(this)
        val before = rec.childCount
        for (k in chosen) when (k) {
            ProgressRecord.LONGEST -> rides.maxByOrNull { it.distanceM }?.let { ride(k.label, Units.dist1(it.distanceM), it) }
            ProgressRecord.TIME -> rides.maxByOrNull { it.seconds }?.let { ride(k.label, hm(it.seconds), it) }
            ProgressRecord.SPEED -> rides.filter { it.distanceM >= ProgressRecord.SPEED_MIN_M && it.movingSeconds > 0 }
                .maxByOrNull { it.avgSpeedKmh }?.let { ride(k.label, Units.speed1(it.avgSpeedKmh), it) }
            ProgressRecord.CLIMB -> rides.maxByOrNull { it.climbM }?.takeIf { it.climbM >= 1 }?.let { ride(k.label, Units.height0(it.climbM), it) }
            // 30 minutes of riding, and at least 10 of them with cadence (a sensor that dropped out early can't set it)
            ProgressRecord.CADENCE -> rides.filter { it.seconds >= ProgressRecord.CADENCE_MIN_S && it.cadCount >= ProgressRecord.CADENCE_DATA_S }
                .maxByOrNull { it.cadAvg!! }?.let { ride(k.label, "${it.cadAvg} rpm", it) }
            ProgressRecord.ZONE -> rides.maxByOrNull { it.hrIn }?.takeIf { it.hrIn > 0 }?.let { ride(k.label, hm(it.hrIn), it) }
            ProgressRecord.WEEK -> rides.groupBy { weekOf(dateOf(it.startMs)) }.maxByOrNull { (_, rs) -> rs.sumOf { it.distanceM } }?.let { (w, rs) ->
                val title = "Week of ${w.format(rdf)}"
                record(k.label, Units.dist1(rs.sumOf { it.distanceM }), title, "Opens its numbers.") { periodDetails(title, rs) }
            }
            ProgressRecord.MONTH -> rides.groupBy { dateOf(it.startMs).withDayOfMonth(1) }.maxByOrNull { (_, rs) -> rs.sumOf { it.distanceM } }?.let { (m, rs) ->
                val title = m.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault()))
                record(k.label, Units.dist1(rs.sumOf { it.distanceM }), title, "Opens its numbers.") { periodDetails(title, rs) }
            }
            ProgressRecord.STREAK -> ProgressRecord.longestStreak(rides.map { weekOf(dateOf(it.startMs)) }.toSet())?.let { (first, last) ->
                val weeks = (java.time.temporal.ChronoUnit.WEEKS.between(first, last) + 1).toInt()
                val ongoing = !last.isBefore(weekStart.minusWeeks(1))   // this week or last: it can still grow
                val dates = if (ongoing) "since ${first.format(rdf)}" else "${first.format(rdf)} to ${last.plusDays(6).format(rdf)}"
                val inStreak = rides.filter { weekOf(dateOf(it.startMs)).let { w -> !w.isBefore(first) && !w.isAfter(last) } }
                val length = "$weeks week" + (if (weeks == 1) "" else "s")
                record(k.label, length, dates, "Opens its numbers.") { periodDetails("Streak: $length, $dates", inStreak) }
            }
        }
        if (rec.childCount == before) rec.addView(Ui.text(this, if (chosen.isEmpty()) "No records chosen." else "No records yet.",
            14f, Ui.QUIET).apply { setPadding(0, (10 * dp).toInt(), 0, 0) })
        body.addView(rec, Ui.cardParams(this, 4))

        // Chart by week, month or year: bar = total, dot = longest ride; under each bar the heart rate zone and cadence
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
            val cadCount = rs.sumOf { it.cadCount }
            WeekBar(key.format(labelFmt), Units.d(rs.sumOf { it.distanceM }), rs.maxOfOrNull { Units.d(it.distanceM) } ?: 0.0,
                rs.sumOf { it.hrBelow }, rs.sumOf { it.hrIn }, rs.sumOf { it.hrAbove },
                if (cadCount > 0) (rs.sumOf { it.cadSum } / cadCount).toInt() else null)
        }
        body.addView(Ui.section(this, "${Units.dist} per ${period.unit}"))
        body.addView(Ui.pillRow(this, Period.values().map { p ->
            Ui.pill(this, p.title, null, selected = p == period) { if (p != period) { period = p; render(everyRide) } }
        }))
        val chartCard = Ui.card(this)
        chartCard.addView(WeekChart(this, bars) { i -> periodDetails(bars[i].label, byPeriod[periods[i]].orEmpty()) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (230 * dp).toInt()))
        chartCard.addView(Ui.text(this, "\u25CF longest single ride  \u00B7  tap a bar for its numbers", 12f, Ui.QUIET).apply {
            setPadding(0, (8 * dp).toInt(), 0, 0) })
        body.addView(chartCard, Ui.cardParams(this, 8))

        // Every ride, newest first, each a card that opens its summary
        body.addView(Ui.section(this, "Rides"))
        val df = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", Locale.getDefault())
        val newestFirst = rides.reversed()
        // The newest 15, then 30 more at a time, added in place (no redraw of the whole screen)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(list)
        fun addRide(r: RideStats) {
            val date = Instant.ofEpochMilli(r.startMs).atZone(zone).format(df)
            val card = Ui.card(this).apply {
                isClickable = true
                setOnClickListener {
                    startActivity(android.content.Intent(this@HistoryActivity, RideDetailActivity::class.java)
                        .putExtra(RideDetailActivity.EXTRA_NAME, r.name))
                }
            }
            val bikeTag = if (bikeCount > 1 && bikeFilter == null && r.bike.isNotEmpty()) "  \u00B7  ${r.bike}" else ""
            val recovery = RideFeel.Tag.RECOVERY in RideFeel.get(this, r.name).tags
            card.addView(LinearLayout(this).apply {
                gravity = android.view.Gravity.CENTER_VERTICAL
                addView(Ui.text(context, "$date$bikeTag", 15f, bold = true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                if (recovery) addView(Ui.text(context, "Recovery", 12f, Ui.SOFT).apply {
                    background = Ui.cardBg(context, 10f, Color.rgb(30, 30, 30))
                    setPadding((8 * dp).toInt(), (2 * dp).toInt(), (8 * dp).toInt(), (2 * dp).toInt())
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    rightMargin = (8 * dp).toInt() })
                addView(Ui.text(context, "\u203A", 18f, Ui.QUIET))
            })
            val line = String.format(Locale.US, "%s \u00B7 %s \u00B7 %s climb",
                Units.dist1(r.distanceM), hm(r.seconds), Units.height0(r.climbM))
            card.addView(Ui.text(this, line, 14f, Ui.SOFT).apply { setPadding(0, (4 * dp).toInt(), 0, (6 * dp).toInt()) })
            // Heart rate time in each zone, labelled with the share in the zone
            if (r.hrCount > 0) card.addView(LinearLayout(this).apply {
                gravity = android.view.Gravity.CENTER_VERTICAL
                addView(Ui.text(context, "HR zone", 12f, Ui.QUIET), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    rightMargin = (8 * dp).toInt() })
                addView(Ui.ZoneStrip(context, r.hrBelow, r.hrIn, r.hrAbove), LinearLayout.LayoutParams(0, (6 * dp).toInt(), 1f))
                addView(Ui.text(context, "${r.pct(r.hrIn, r.hrCount)}% in", 12f, Ui.QUIET), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    leftMargin = (8 * dp).toInt() })
            })
            val extra = "Average: " + listOfNotNull(Units.speed1(r.avgSpeedKmh),
                r.hrAvg?.let { "HR $it" }, r.cadAvg?.let { "cadence $it rpm" }).joinToString(" \u00B7 ")
            val goals = if (r.goalsTotal > 0) "goals ${r.goalsMet}/${r.goalsTotal}" else null
            // Averages as small tiles, as on the ride summary: speed, heart rate, cadence (each only when measured)
            val tiles = listOfNotNull(
                Ui.statTile(this, String.format(Locale.US, "%.1f", Units.s(r.avgSpeedKmh)), "${Units.speed} avg", 18f, Color.rgb(30, 30, 30)),
                r.hrAvg?.let { Ui.statTile(this, it.toString(), "HR avg", 18f, Color.rgb(30, 30, 30)) },
                r.cadAvg?.let { Ui.statTile(this, it.toString(), "rpm avg", 18f, Color.rgb(30, 30, 30)) })
            card.addView(LinearLayout(this).apply {
                setPadding(0, (8 * dp).toInt(), 0, 0)
                tiles.forEachIndexed { i, t ->
                    addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (i > 0) marginStart = (6 * dp).toInt() })
                }
                // Keep the tiles the same width whether or not heart rate and cadence were measured
                repeat(3 - tiles.size) { addView(View(context), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = (6 * dp).toInt() }) }
            })
            if (goals != null) {
                val all = r.goalsMet == r.goalsTotal
                card.addView(Ui.text(this, goals + if (all) " \u2713" else "", 13f, if (all) Color.rgb(76, 175, 80) else Zones.AMBER, bold = true).apply {
                    gravity = android.view.Gravity.END; setPadding(0, (6 * dp).toInt(), 0, 0)
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            card.contentDescription = "$date$bikeTag" + (if (recovery) ", recovery ride" else "") + ", $line" +
                (if (r.hrCount > 0) ", heart rate in zone ${r.pct(r.hrIn, r.hrCount)} percent" else "") + ", $extra" + (goals?.let { ", $it" } ?: "")
            list.addView(card, Ui.cardParams(this, 8))
        }
        var shownCount = 0
        val moreRow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun showMore() {
            val next = newestFirst.drop(shownCount).take(if (shownCount == 0) 15 else 30)
            next.forEach { addRide(it) }
            shownCount += next.size
            moreRow.removeAllViews()
            val left = newestFirst.size - shownCount
            if (left > 0) moreRow.addView(Ui.pillRow(this, listOf(
                Ui.pill(this, "Show ${minOf(30, left)} more ($left not shown)", null) { showMore() })))
        }
        showMore()
        body.addView(moreRow)
        body.addView(View(this), LinearLayout.LayoutParams(1, (24 * dp).toInt()))
    }

    /** Which records Progress shows. */
    private fun chooseRecords() {
        val all = ProgressRecord.values()
        val on = RecordStore.chosen(this)
        val checked = BooleanArray(all.size) { all[it] in on }
        android.app.AlertDialog.Builder(this).setTitle("Records to show")
            .setMultiChoiceItems(all.map { it.label + it.shownNote }.toTypedArray(), checked) { _, i, v -> checked[i] = v }
            .setPositiveButton("Save") { _, _ -> RecordStore.set(this, all.filterIndexed { i, _ -> checked[i] }); render(allRides) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** A period's exact numbers, when its bar is tapped. */
    private fun periodDetails(label: String, rs: List<RideStats>) {
        if (rs.isEmpty()) return
        fun hm(s: Long) = String.format(Locale.US, "%d:%02d h", s / 3600, (s / 60) % 60)
        val hrCount = rs.sumOf { it.hrCount }
        val cadCount = rs.sumOf { it.cadCount }
        val lines = listOfNotNull(
            "Total: ${Units.dist1(rs.sumOf { it.distanceM })}",
            "Rides: ${rs.size}",
            "Longest ride: ${Units.dist1(rs.maxOf { it.distanceM })}",
            "Time: ${hm(rs.sumOf { it.seconds })}",
            "Climb: ${Units.height0(rs.sumOf { it.climbM })}",
            if (hrCount > 0) "Heart rate: ${rs.sumOf { it.hrBelow } * 100 / hrCount}% below, " +
                "${rs.sumOf { it.hrIn } * 100 / hrCount}% in, ${rs.sumOf { it.hrAbove } * 100 / hrCount}% above zone" else null,
            if (cadCount > 0) "Average cadence: ${rs.sumOf { it.cadSum } / cadCount} rpm" else null)
        android.app.AlertDialog.Builder(this).setTitle(label).setMessage(lines.joinToString("\n"))
            .setPositiveButton("OK", null).show()
    }

    /** Background for the ⓘ button. */
    private fun progressInfo() =
        "Long-ride goal: each week one long, easy ride a little longer than your longest of the last two weeks " +
        "(+5, +10 or +15%, the pace you choose). Every 4th week is an easy week, at about 75% of it. The target " +
        "builds on what you actually rode, so a missed week just means it waits. The plan uses rides on all bikes.\n\n" +
        "A rough guide, not medical or coaching advice. Ease off if rides feel too hard.\n\n" +
        "Chart: bar = total distance in the period, dot = its longest single ride; tap a bar for its exact numbers. Under each bar, the time " +
        "in your heart rate zone (blue below, white in, amber above) and the average cadence.\n\n" +
        "Records: choose which to show. Fastest average speed counts rides of 10 km (6.2 mi) or more, highest average " +
        "cadence rides of 30 minutes or more with at least 10 minutes of cadence. A streak is weeks in a row with at least one ride. Tap a record to open " +
        "its ride, or its week's, month's or streak's numbers.\n\n" +
        "Ride cards: the bar shows the ride's time below (blue), in (white) and above (amber) your heart rate zone, " +
        "with the share in the zone beside it. The last line has the ride's averages."
}

/** The records Progress can show, in the order shown; the first four are on until changed. */
enum class ProgressRecord(val label: String, private val note: String = "") {
    LONGEST("Longest ride"), TIME("Longest time"), SPEED("Fastest average speed", " (10 km or more)"), CLIMB("Most climb"),
    CADENCE("Highest average cadence", " (30 min or more)"), ZONE("Most time in heart rate zone"),
    WEEK("Biggest week"), MONTH("Biggest month"), STREAK("Longest streak", " (weeks in a row)");

    /** What the chooser says about the record, in the chosen units. */
    val shownNote get() = if (this == SPEED && Units.miles) " (6.2 mi or more)" else note

    companion object {
        const val SPEED_MIN_M = 10_000.0
        const val CADENCE_MIN_S = 30 * 60L
        const val CADENCE_DATA_S = 10 * 60L
        val DEFAULT = listOf(LONGEST, TIME, SPEED, CLIMB)

        /** First and last week (Mondays) of the longest run of weeks in a row with rides; the latest on a tie. */
        fun longestStreak(weeks: Set<LocalDate>): Pair<LocalDate, LocalDate>? {
            var best: Pair<LocalDate, LocalDate>? = null
            var bestLen = 0L
            for (w in weeks.sorted()) {
                if (w.minusWeeks(1) in weeks) continue        // not the start of a run
                var end = w
                while (end.plusWeeks(1) in weeks) end = end.plusWeeks(1)
                val len = java.time.temporal.ChronoUnit.WEEKS.between(w, end) + 1
                if (len >= bestLen) { bestLen = len; best = w to end }
            }
            return best
        }
    }
}

/** The chosen records, kept with the display settings (and so in backups). */
object RecordStore {
    private const val KEY = "records"
    fun chosen(ctx: Context): List<ProgressRecord> {
        val s = ctx.getSharedPreferences("display", 0).getString(KEY, null) ?: return ProgressRecord.DEFAULT
        val names = s.split(',').filter { it.isNotEmpty() }.toSet()
        return ProgressRecord.values().filter { it.name in names }
    }
    fun set(ctx: Context, list: List<ProgressRecord>) =
        ctx.getSharedPreferences("display", 0).edit().putString(KEY, list.joinToString(",") { it.name }).apply()
}

/** Shared by the import picker in HistoryActivity. */
private const val PICK_RIDES = 21

data class WeekBar(val label: String, val totalKm: Double, val longestKm: Double,
                   val hrBelow: Long = 0, val hrIn: Long = 0, val hrAbove: Long = 0, val cadence: Int? = null)

/** The long-ride goal as one bar: 0 to the goal, filled to your recent longest, a mark at this week's target. */
class GoalBar(ctx: Context, private val goal: Int, private val longest: Double, private val target: Int) : View(ctx) {
    private val dp = resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(46, 46, 46) }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(200, 200, 200) }
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 2 * dp }
    init { contentDescription = "Longest recent ride ${Units.distKm1(longest)} of ${Units.kmText(goal)}; this week's target ${Units.kmText(target)}" }
    override fun onDraw(c: Canvas) {
        val h = 8 * dp; val y = (height - h) / 2; val r = h / 2
        val w = width.toFloat() - 4 * dp
        c.drawRoundRect(2 * dp, y, 2 * dp + w, y + h, r, r, track)
        val fx = (longest / goal).coerceIn(0.0, 1.0).toFloat() * w
        if (fx > 0) c.drawRoundRect(2 * dp, y, 2 * dp + fx, y + h, r, r, fill)
        val tx = 2 * dp + (target.toDouble() / goal).coerceIn(0.0, 1.0).toFloat() * w
        c.drawCircle(tx.coerceIn(height / 2f, width - height / 2f), height / 2f, height / 2f - 2 * dp, mark)
    }
}

/** Bar chart: one bar per period, a dot for the longest ride; under each bar its heart rate zone and cadence. */
class WeekChart(ctx: Context, private val bars: List<WeekBar>, private val onBar: ((Int) -> Unit)? = null) : View(ctx) {
    /** Tap a bar: its period's exact numbers (only if the finger lifts on the bar it went down on). */
    private var downBar = -1
    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        if (onBar == null || bars.isEmpty()) return false
        val i = (e.x / (width.toFloat() / bars.size)).toInt().coerceIn(0, bars.size - 1)
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> downBar = i
            android.view.MotionEvent.ACTION_UP -> { if (i == downBar && bars[i].totalKm > 0) { onBar.invoke(i); performClick() }; downBar = -1 }
            android.view.MotionEvent.ACTION_CANCEL -> downBar = -1
        }
        return true
    }
    override fun performClick(): Boolean = super.performClick()

    private val dp = resources.displayMetrics.density
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(110, 110, 110) }   // grey: blue means "below zone"
    private val zp = Paint(Paint.ANTI_ALIAS_FLAG)
    private val quiet = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(138, 138, 138); textSize = 10 * dp; textAlign = Paint.Align.CENTER; fontFeatureSettings = "tnum"
    }
    init {
        val withRides = bars.filter { it.totalKm > 0 }
        contentDescription = if (withRides.isEmpty()) "No rides in these periods" else
            "Distance per period: " + withRides.joinToString("; ") { String.format(Locale.US, "%s %.0f %s", it.label, it.totalKm, Units.dist) }
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(170, 170, 170); textSize = 11 * dp; textAlign = Paint.Align.CENTER
        fontFeatureSettings = "tnum"
    }

    override fun onDraw(c: Canvas) {
        val top = 16 * dp; val bottom = height - 48 * dp
        val maxKm = max(bars.maxOfOrNull { it.totalKm } ?: 0.0, 10.0) * 1.05
        fun y(km: Double) = (bottom - (bottom - top) * (km / maxKm)).toFloat()
        val slot = width.toFloat() / bars.size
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
            // Heart rate zone strip and average cadence under the bar
            val all = (b.hrBelow + b.hrIn + b.hrAbove).toFloat()
            if (all > 0) {
                var x = cx - bw / 2
                for ((v, col) in listOf(b.hrBelow to Zones.BLUE, b.hrIn to Color.rgb(232, 232, 232), b.hrAbove to Zones.AMBER)) {
                    val ww = bw * v / all
                    zp.color = col; c.drawRect(x, bottom + 6 * dp, x + ww, bottom + 10 * dp, zp); x += ww
                }
            }
            b.cadence?.let { c.drawText(it.toString(), cx, bottom + 24 * dp, quiet) }
            c.drawText(b.label, cx, height - 4 * dp, txt)
        }
    }
}
