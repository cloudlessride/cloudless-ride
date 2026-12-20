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

/** Progress across rides: weekly totals, the long-ride build-up, and every ride. */
class HistoryActivity : Activity() {

    private val dp by lazy { resources.displayMetrics.density }
    private lateinit var body: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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

    /** Pick ride CSVs, for example from Downloads/RideCadence of the earlier app. */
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
        text("Importing ${uris.size} file(s)...", 15f)
        Thread {
            val r = try { RideImporter.import(this, uris) } catch (_: Exception) { null }
            val rides = try { HistoryStore.load(this) } catch (_: Exception) { emptyList() }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                render(rides)
                val msg = if (r == null) "Import failed." else
                    "Imported ${r.copied}, ${r.addedToProgress} added to Progress" +
                    (if (r.skipped > 0) ", ${r.skipped} already here" else "") +
                    (if (r.notRides > 0) ", ${r.notRides} not ride files" else "") +
                    (if (r.copied > r.addedToProgress) ". Rides under a minute or with gaps aren't listed." else ".")
                android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_LONG).show()
            }
        }.start()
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
        text("Import rides from files", 15f, Zones.BLUE).apply {
            setPadding(0, (8 * dp).toInt(), 0, (8 * dp).toInt())
            setOnClickListener { pickRides() }
        }
        // Bike filter, once there is more than one bike (or rides from more than one)
        val bikeCount = (BikeStore.all(this).map { it.csvName } + everyRide.map { it.bike }).distinct().size
        if (bikeCount > 1 || bikeFilter != null) {
            text("Bike: ${bikeLabel(bikeFilter)}  \u25BE", 16f, Zones.BLUE, bold = true).apply {
                setPadding(0, (8 * dp).toInt(), 0, (8 * dp).toInt())
                setOnClickListener { chooseBike() }
            }
        }

        if (rides.isEmpty()) {
            text(if (bikeFilter != null) "No rides on this bike yet."
                 else "No complete rides yet. After your next ride, it shows up here.", 16f)
            return
        }

        // The build-up toward the goal
        val longestRecent = Plan.recentLongestKm(rides, now)
        val next = Plan.nextLongRideKm(rides, now)
        val weeks = Plan.weeksToGoal(rides, now)
        text("\nTOWARD ${Plan.GOAL_KM} KM", 15f, Color.GRAY, bold = true)
        text(String.format(Locale.US, "Longest ride, last 2 weeks: %.1f km", longestRecent), 17f)
        text("Next long ride: $next km", 17f, bold = true)
        text(if (weeks == 0) "Goal distance reached. Keep riding it comfortably."
             else "About $weeks weeks to go at +10% per week.", 15f, Color.LTGRAY)

        // Weekly chart, last 8 weeks
        val zone = ZoneId.systemDefault()
        fun weekOf(ms: Long): LocalDate =
            Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val thisWeek = weekOf(now)
        val weekStarts = (7 downTo 0).map { thisWeek.minusWeeks(it.toLong()) }
        val byWeek = rides.groupBy { weekOf(it.startMs) }
        val bars = weekStarts.map { w ->
            val rs = byWeek[w].orEmpty()
            WeekBar(
                label = w.format(DateTimeFormatter.ofPattern("d/M")),
                totalKm = rs.sumOf { it.distanceM } / 1000,
                longestKm = rs.maxOfOrNull { it.distanceM / 1000 } ?: 0.0
            )
        }
        text("\nKM PER WEEK", 15f, Color.GRAY, bold = true)
        text("Bar: total for the week.  Dot: longest single ride.", 13f, Color.GRAY)
        body.addView(WeekChart(this, bars), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (190 * dp).toInt()))

        // Weekly table: the two things to improve, cadence and heart rate zone
        text("\n" + String.format(Locale.US, "%-6s %6s  %8s  %7s", "WEEK", "KM", "CADENCE", "HR ZONE"), 13f, Color.GRAY, bold = true, mono = true)
        for (w in weekStarts.reversed()) {
            val rs = byWeek[w].orEmpty()
            if (rs.isEmpty()) continue
            val km = rs.sumOf { it.distanceM } / 1000
            val cadCount = rs.sumOf { it.cadCount }
            val cad = if (cadCount > 0) (rs.sumOf { it.cadSum } / cadCount).toString() else "--"
            val hrCount = rs.sumOf { it.hrCount }
            val hrIn = if (hrCount > 0) "${rs.sumOf { it.hrIn } * 100 / hrCount}%" else "--"
            text(String.format(Locale.US, "%-6s %6.1f  %4s rpm  %7s",
                w.format(DateTimeFormatter.ofPattern("d/M")), km, cad, hrIn), 13f, mono = true)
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
class WeekChart(ctx: Context, private val bars: List<WeekBar>) : View(ctx) {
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
        val maxKm = max(Plan.GOAL_KM.toDouble(), bars.maxOfOrNull { it.totalKm } ?: 0.0) * 1.05
        fun y(km: Double) = (bottom - (bottom - top) * (km / maxKm)).toFloat()
        val slot = width.toFloat() / bars.size
        // Goal line
        val gy = y(Plan.GOAL_KM.toDouble())
        c.drawLine(0f, gy, width.toFloat(), gy, goal)
        txt.textAlign = Paint.Align.LEFT
        c.drawText("goal ${Plan.GOAL_KM} km", 2 * dp, gy - 4 * dp, txt)
        txt.textAlign = Paint.Align.CENTER
        bars.forEachIndexed { i, b ->
            val cx = slot * i + slot / 2
            val bw = slot * 0.55f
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
