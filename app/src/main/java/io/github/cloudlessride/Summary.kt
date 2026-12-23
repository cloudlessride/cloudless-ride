package io.github.cloudlessride

import android.content.ContentUris
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.provider.MediaStore
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/**
 * A light picture of the ride for the summary: one point every 10 s
 * (averages over those 10 s), about 650 points for a 1 h 48 min ride.
 */
class RideSeries {
    var t = FloatArray(512); var hr = FloatArray(512); var cad = FloatArray(512)
    var speed = FloatArray(512); var elev = FloatArray(512)
    var lat = DoubleArray(512); var lon = DoubleArray(512)
    var size = 0; private set
    /** Elapsed seconds where the height reached the GPS-set level; before it, the barometer line shifted to match. NaN: no settling stretch. */
    var elevSettledT = Float.NaN

    fun add(tS: Float, h: Float, c: Float, s: Float, e: Float, la: Double, lo: Double) {
        if (size == t.size) {
            val n = size * 2
            t = t.copyOf(n); hr = hr.copyOf(n); cad = cad.copyOf(n); speed = speed.copyOf(n)
            elev = elev.copyOf(n); lat = lat.copyOf(n); lon = lon.copyOf(n)
        }
        t[size] = tS; hr[size] = h; cad[size] = c; speed[size] = s; elev[size] = e
        lat[size] = la; lon[size] = lo; size++
    }

    /** Collects 1-second readings and stores their 10-second averages (NaN = no reading). */
    class Builder {
        val series = RideSeries()
        private var n = 0; private var hrS = 0.0; private var hrN = 0; private var cadS = 0.0; private var cadN = 0
        private var spS = 0.0; private var spN = 0; private var e = Float.NaN; private var eRaw = Float.NaN
        private var la = Double.NaN; private var lo = Double.NaN
        private val raws = ArrayList<Float>()

        /** [elev]: height on the GPS-set level (null until set); [rawAlt]: the barometer's own height. */
        fun add(elapsedS: Long, hr: Int?, cad: Int?, speed: Double?, elev: Double?, lat: Double?, lon: Double?, rawAlt: Double? = null) {
            hr?.let { hrS += it; hrN++ }; cad?.let { cadS += it; cadN++ }; speed?.let { spS += it; spN++ }
            elev?.let { e = it.toFloat() }; rawAlt?.let { eRaw = it.toFloat() }
            if (lat != null && lon != null) { la = lat; lo = lon }
            if (++n >= 10) flush(elapsedS)
        }

        /** At Stop (or the end of a file): keep the last few seconds too. Puts both heights on one scale. */
        fun finish(elapsedS: Long): RideSeries {
            if (n > 0) flush(elapsedS)
            val j = ElevationJoin.join(series.elev.copyOf(series.size), raws.toFloatArray())
            System.arraycopy(j.elev, 0, series.elev, 0, j.elev.size)
            if (j.settledAt > 0) series.elevSettledT = series.t[j.settledAt]
            return series
        }

        private fun flush(elapsedS: Long) {
            series.add(elapsedS.toFloat(),
                if (hrN > 0) (hrS / hrN).toFloat() else Float.NaN,
                if (cadN > 0) (cadS / cadN).toFloat() else Float.NaN,
                if (spN > 0) (spS / spN).toFloat() else Float.NaN, e, la, lo)
            raws.add(eRaw)
            n = 0; hrS = 0.0; hrN = 0; cadS = 0.0; cadN = 0; spS = 0.0; spN = 0
        }
    }
}

/** Reads a saved ride file back: totals plus the 10-second picture. */
object RideReader {
    fun read(ctx: Context, name: String): Pair<RideStats, RideSeries>? {
        val resolver = ctx.contentResolver
        val projection = arrayOf(MediaStore.Downloads._ID)
        val sel = "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} = ?"
        val id = resolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, projection, sel,
            arrayOf("$name.csv", android.os.Environment.DIRECTORY_DOWNLOADS + "/CloudlessRide/"), null)
            ?.use { if (it.moveToFirst()) it.getLong(0) else null } ?: return null
        val uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id)
        val lines = resolver.openInputStream(uri)?.bufferedReader()?.use { it.readLines() } ?: return null
        if (lines.size < 3) return null
        val header = lines[0].split(',')
        val elevCol = header.indexOf("elevation_m")
        val bikeCol = header.indexOf("bike")
        val rows = lines.drop(1).map { it.split(',') }.filter { it.size >= 11 }
        if (rows.isEmpty()) return null
        val start = try { Instant.parse(rows[0][0]).toEpochMilli() } catch (_: Exception) { return null }
        val stats = RideStats(name, start)
        if (bikeCol >= 0) stats.bike = rows[0].getOrNull(bikeCol).orEmpty()
        val b = RideSeries.Builder()
        var lastEl = 0L
        for (r in rows) {
            val el = r[1].toLongOrNull() ?: continue
            lastEl = el
            val hr = r[2].toIntOrNull(); val cad = r[3].toIntOrNull(); val sp = r[4].toDoubleOrNull()
            val alt = r[7].toDoubleOrNull()
            val elev = if (elevCol >= 0 && elevCol < r.size) r[elevCol].toDoubleOrNull() else null
            stats.add(el, hr, cad, sp, r[6].toDoubleOrNull() ?: 0.0, alt)
            b.add(el, hr, cad, sp, elev, r[9].toDoubleOrNull(), r[10].toDoubleOrNull(), rawAlt = alt)
        }
        return stats to b.finish(lastEl)
    }
}

/** Builds the visual ride summary: used after Stop and when a ride is opened from Progress. */
object SummaryBuilder {

    /** "HOW DID IT FEEL?": effort (one, tap again to clear) and context tags (any), saved at once, no prompts. */
    private fun feelCard(ctx: Context, rideName: String): View {
        val dp = ctx.resources.displayMetrics.density
        var feel = RideFeel.get(ctx, rideName)
        val card = Ui.card(ctx)
        card.addView(Ui.text(ctx, "HOW DID IT FEEL?", 12f, Ui.QUIET, bold = true).apply { setPadding(0, 0, 0, (6 * dp).toInt()) })
        val effortBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val tagBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(0, (8 * dp).toInt(), 0, 0) }
        card.addView(effortBox); card.addView(tagBox)
        fun pill(label: String, selected: Boolean, what: String, onTap: () -> Unit) =
            Ui.pill(ctx, label, null, selected = selected, onClick = onTap).apply {
                minHeight = (48 * dp).toInt()
                contentDescription = "$what: $label, ${if (selected) "selected" else "not selected"}"
            }
        lateinit var draw: () -> Unit
        draw = {
            effortBox.removeAllViews(); tagBox.removeAllViews()
            effortBox.addView(Ui.pillRow(ctx, RideFeel.Effort.values().map { e ->
                pill(e.label, feel.effort == e, "Effort") {
                    feel = feel.copy(effort = if (feel.effort == e) null else e); RideFeel.save(ctx, rideName, feel); draw()
                }
            }))
            tagBox.addView(Ui.pillRow(ctx, RideFeel.Tag.values().map { t ->
                pill(t.label, t in feel.tags, "Tag") {
                    feel = feel.copy(tags = if (t in feel.tags) feel.tags - t else feel.tags + t); RideFeel.save(ctx, rideName, feel); draw()
                }
            }))
        }
        draw()
        return card
    }

    /** "INSIGHT (TEST)": the headline, an optional detail line, and an info button with how it was worked out. */
    private fun insightCard(ctx: Context, r: RideInsights.Report, onFeedback: ((String, String?) -> Unit)?): View {
        val dp = ctx.resources.displayMetrics.density
        val card = Ui.card(ctx)
        card.addView(LinearLayout(ctx).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(Ui.text(ctx, "INSIGHT (TEST)", 12f, Ui.QUIET, bold = true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(Ui.text(ctx, "\u24D8", 20f, Ui.SOFT).apply {
                gravity = android.view.Gravity.CENTER
                isClickable = true; isFocusable = true
                contentDescription = "How this insight was worked out"
                setOnClickListener { Ui.infoSheet(ctx, "Insight details", r.diagnosticsText) }
            }, LinearLayout.LayoutParams((48 * dp).toInt(), (48 * dp).toInt()))
        })
        card.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(Ui.text(ctx, r.headline.orEmpty(), 16f, Color.WHITE, bold = true))
            r.detail?.let { addView(Ui.text(ctx, it, 13f, Ui.SOFT).apply { setPadding(0, (4 * dp).toInt(), 0, 0) }) }
            isScreenReaderFocusable = true
            contentDescription = "Insight, test. " + r.headline + (r.detail?.let { " $it" } ?: "")
        })
        // Test feedback: kept in a log on this phone, to judge how often the insights are right
        if (onFeedback != null) {
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(0, (6 * dp).toInt(), 0, 0) }
            fun saved() { row.removeAllViews(); row.addView(Ui.text(ctx, "Saved locally \u2713", 13f, Ui.QUIET)) }
            fun send(choice: String, tag: String?) { onFeedback(choice, tag); saved() }
            fun askTag(choice: String) {
                val tags = arrayOf("Wind", "Heat", "Tired", "Fresh", "Traffic", "Sensor glitch", "Skip")
                android.app.AlertDialog.Builder(ctx).setTitle("$choice: anything that might explain it?")
                    .setItems(tags) { _, i -> send(choice, tags[i].takeIf { it != "Skip" }) }
                    .setNegativeButton("Cancel", null).show()
            }
            if (RideInsights.feedbackGiven(r.rideName)) saved()
            else row.addView(Ui.pillRow(ctx, listOf(
                Ui.pill(ctx, "Accurate", null) { send("Accurate", null) },
                Ui.pill(ctx, "Off", null) { askTag("Off") },
                Ui.pill(ctx, "Unsure", null) { askTag("Unsure") }).onEach { it.minHeight = (48 * dp).toInt() }))
            card.addView(row)
        }
        return card
    }


    fun build(
        ctx: Context, st: RideStats, series: RideSeries?, goalLines: List<Pair<Boolean, String>>,
        routeLine: String?, previous: RideStats?, planLine: String?, message: String?,
        insight: RideInsights.Report? = null, onInsightFeedback: ((String, String?) -> Unit)? = null,
        /** Room kept clear at the end of the title lines, for a button floating over them. */
        titleEndRoomPx: Int = 0
    ): LinearLayout {
        val dp = ctx.resources.displayMetrics.density
        val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        fun txt(s: String, size: Float, color: Int = Color.WHITE, bold: Boolean = false) = TextView(ctx).apply {
            text = s; textSize = size; setTextColor(color); fontFeatureSettings = "tnum"
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }
        fun section(s: String) = root.addView(txt(s, 12f, Color.rgb(138, 138, 138), bold = true).apply {
            setPadding(0, (16 * dp).toInt(), 0, (6 * dp).toInt())
        })
        fun hm(sec: Long) = String.format(Locale.US, "%d:%02d", sec / 3600, (sec / 60) % 60)
        /** A chart section: its own card, title inside, so each chart has a clear edge. */
        fun chartCard(title: String): LinearLayout {
            val card = Ui.card(ctx)
            card.addView(txt(title, 12f, Color.rgb(138, 138, 138), bold = true).apply { setPadding(0, 0, 0, (8 * dp).toInt()) })
            root.addView(card, Ui.cardParams(ctx, 10))
            return card
        }

        // Title
        val date = Instant.ofEpochMilli(st.startMs).atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", Locale.getDefault()))
        root.addView(txt(date, 20f, bold = true).apply { setPaddingRelative(0, 0, titleEndRoomPx, 0) })
        root.addView(txt(if (st.bike.isNotEmpty()) "Ride summary \u00B7 ${st.bike}" else "Ride summary", 13f, Color.rgb(138, 138, 138))
            .apply { setPaddingRelative(0, 0, titleEndRoomPx, 0) })

        // Goals as chips
        if (goalLines.isNotEmpty()) {
            section("GOALS")
            for ((met, line) in goalLines) {
                root.addView(txt((if (met) "✓ " else "✗ ") + line, 14f,
                    if (met) Color.rgb(143, 214, 148) else Color.rgb(255, 201, 77)).apply {
                    background = GradientDrawable().apply {
                        cornerRadius = 14 * dp
                        setColor(if (met) Color.rgb(29, 58, 31) else Color.rgb(61, 44, 5))
                    }
                    setPadding((10 * dp).toInt(), (5 * dp).toInt(), (10 * dp).toInt(), (5 * dp).toInt())
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = (6 * dp).toInt()
                })
            }
        }

        // Four tiles
        section("THE RIDE")
        fun tile(value: String, label: String) = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { cornerRadius = 10 * dp; setColor(Color.rgb(21, 21, 21)) }
            setPadding((10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt())
            addView(txt(value, 24f, bold = true)); addView(txt(label, 12f, Color.rgb(138, 138, 138)))
        }
        fun tileRow(a: View, b: View) = LinearLayout(ctx).apply {
            val lp = { LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (4 * dp).toInt(); marginStart = (4 * dp).toInt(); bottomMargin = (8 * dp).toInt() } }
            addView(a, lp()); addView(b, lp())
        }
        root.addView(tileRow(
            tile(String.format(Locale.US, "%.1f", Units.d(st.distanceM)), Units.dist),
            tile(hm(st.movingSeconds), "moving (${hm(st.seconds)} total)")))
        root.addView(tileRow(
            tile(String.format(Locale.US, "%.1f", Units.s(st.avgSpeedKmh)), "${Units.speed} average"),
            tile(String.format(Locale.US, "%.0f", Units.h(st.climbM)), "${Units.height} climbed")))

        // Ride insight (test): one line, worked out on this phone from earlier rides
        insight?.takeIf { it.headline != null }?.let { root.addView(insightCard(ctx, it, onInsightFeedback), Ui.cardParams(ctx, 4)) }
        // How did it feel: optional, saved as soon as a pill is tapped
        root.addView(feelCard(ctx, st.name), Ui.cardParams(ctx, 8))

        val chartH = (84 * dp).toInt()
        fun chartLp() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, chartH).apply { topMargin = (8 * dp).toInt() }

        // Heart rate
        st.hrAvg?.let { avg ->
            val card = chartCard("HEART RATE: AVG $avg, MAX ${st.hrMax}")
            card.addView(ZoneBar(ctx, st.pct(st.hrBelow, st.hrCount), st.pct(st.hrIn, st.hrCount), st.pct(st.hrAbove, st.hrCount),
                "below", "in zone", "above"), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (34 * dp).toInt()))
            if (series != null && series.size > 3)
                card.addView(LineChart(ctx, series, series.hr, Zones.HR_LOW.toFloat(), Zones.HR_HIGH.toFloat(), null,
                    "zone ${Zones.HR_LOW} to ${Zones.HR_HIGH}", "%.0f", zoneColours = true), chartLp())
        }

        // Speed: line with the average as a dashed reference
        if (series != null && series.size > 3) {
            val card = chartCard(String.format(Locale.US, "SPEED: AVG %.1f %s", Units.s(st.avgSpeedKmh), Units.SPEED))
            // In the chosen unit (km/h or mph); the series itself is km/h
            val shownSpeed = FloatArray(series.speed.size) { i -> Units.s(series.speed[i].toDouble()).toFloat() }
            card.addView(LineChart(ctx, series, shownSpeed, Float.NaN, Float.NaN, Units.s(st.avgSpeedKmh).toFloat(),
                "average", "%.0f"), chartLp())
        }

        // Cadence
        st.cadAvg?.let { avg ->
            val card = chartCard("CADENCE: AVG $avg RPM WHILE PEDALING")
            card.addView(ZoneBar(ctx, st.pct(st.cadBelow, st.cadCount), st.pct(st.cadIn, st.cadCount), st.pct(st.cadAbove, st.cadCount),
                "below ${Zones.CADENCE_LOW}", "${Zones.CADENCE_LOW} to ${Zones.CADENCE_HIGH}", "above"),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (34 * dp).toInt()))
            // 10-second averages while pedaling: coasting-only stretches leave a gap
            if (series != null && series.size > 3) {
                val pedaling = FloatArray(series.size) { i -> series.cad[i].let { if (it >= 1f) it else Float.NaN } }
                if (pedaling.count { !it.isNaN() } > 3)
                    card.addView(LineChart(ctx, series, pedaling, Zones.CADENCE_LOW.toFloat(), Zones.CADENCE_HIGH.toFloat(), null,
                        "zone ${Zones.CADENCE_LOW} to ${Zones.CADENCE_HIGH}", "%.0f", zoneColours = true), chartLp())
            }
        }

        // Elevation and track
        if (series != null && series.size > 3) {
            if ((0 until series.size).count { !series.elev[it].isNaN() } > 3) {
                chartCard("ELEVATION").addView(AreaChart(ctx, series), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (60 * dp).toInt()))
            }
            if ((0 until series.size).count { !series.lat[it].isNaN() } > 3) {
                chartCard("YOUR TRACK").addView(TrackView(ctx, series), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (200 * dp).toInt()))
            }
        }

        routeLine?.let { section("ROUTE"); root.addView(txt(it, 14f, Color.rgb(221, 221, 221))) }

        // Compared with the previous ride
        previous?.let { p ->
            section("COMPARED WITH LAST RIDE")
            val parts = mutableListOf(String.format(Locale.US, "%+.1f %s", Units.d(st.distanceM - p.distanceM), Units.dist))
            val ca = st.cadAvg; val pca = p.cadAvg
            if (ca != null && pca != null) parts.add(String.format(Locale.US, "cadence %+d rpm", ca - pca))
            if (st.hrCount > 0 && p.hrCount > 0) parts.add(String.format(Locale.US, "zone time %+d min", (st.hrIn - p.hrIn) / 60))
            root.addView(txt(parts.joinToString("   "), 14f, Color.rgb(221, 221, 221)))
        }

        val batt = listOfNotNull(st.cscBattery?.let { "cadence sensor $it%" }, st.spdBattery?.let { "speed sensor $it%" },
            st.hrBattery?.let { "heart rate $it%" })
        if (batt.isNotEmpty()) root.addView(txt("Battery: ${batt.joinToString(", ")}", 13f, Color.rgb(170, 170, 170)).apply {
            setPadding(0, (12 * dp).toInt(), 0, 0) })
        planLine?.let { root.addView(txt(it, 14f, Color.rgb(221, 221, 221)).apply {
            setPadding(0, (10 * dp).toInt(), 0, 0) }) }
        message?.takeIf { it.isNotBlank() }?.let {
            root.addView(txt(it, 12f, Color.rgb(120, 120, 120)).apply { setPadding(0, (10 * dp).toInt(), 0, 0) })
        }
        return root
    }
}

/** One stacked bar: below / in / above, in the ride screen's blue, white and amber. */
class ZoneBar(ctx: Context, private val below: Int, private val inside: Int, private val above: Int,
              private val l1: String, private val l2: String, private val l3: String) : View(ctx) {
    private val dp = resources.displayMetrics.density
    init { contentDescription = "$below percent $l1, $inside percent $l2, $above percent $l3" }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(187, 187, 187); textSize = 11 * dp; fontFeatureSettings = "tnum" }
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val bh = 14 * dp
        val total = max(1, below + inside + above).toFloat()
        var x = 0f
        val clip = Path().apply { addRoundRect(0f, 0f, w, bh, bh / 2, bh / 2, Path.Direction.CW) }
        c.save(); c.clipPath(clip)
        for ((v, col) in listOf(below to Zones.BLUE, inside to Color.rgb(232, 232, 232), above to Zones.AMBER)) {
            val ww = w * v / total
            p.color = col; c.drawRect(x, 0f, x + ww, bh, p); x += ww
        }
        c.restore()
        val y = bh + 14 * dp
        txt.textAlign = Paint.Align.LEFT; c.drawText("$l1 $below%", 0f, y, txt)
        txt.textAlign = Paint.Align.CENTER; c.drawText("$l2 $inside%", w / 2, y, txt)
        txt.textAlign = Paint.Align.RIGHT; c.drawText("$l3 $above%", w, y, txt)
    }
}

/** A value over the ride: optional shaded band (heart rate zone) or dashed reference (average). */
class LineChart(ctx: Context, private val s: RideSeries, private val v: FloatArray,
                private val bandLo: Float, private val bandHi: Float, private val ref: Float?,
                private val note: String, private val fmt: String,
                /** Colour the line by the band: blue below, white in, amber above (as the zone bars). */
                private val zoneColours: Boolean = false) : View(ctx) {
    private val dp = resources.displayMetrics.density
    init {
        contentDescription = "Chart over the ride. $note" +
            if (zoneColours) ". Blue below the zone, white in it, amber above." else ""
    }
    private val below = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Zones.BLUE; strokeJoin = Paint.Join.ROUND }
    private val above = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Zones.AMBER; strokeJoin = Paint.Join.ROUND }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.rgb(232, 232, 232); strokeWidth = 1.6f * dp; strokeJoin = Paint.Join.ROUND
    }
    private val band = Paint().apply { color = Color.rgb(31, 31, 31) }
    private val refP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.rgb(140, 140, 140); strokeWidth = 1 * dp
        pathEffect = DashPathEffect(floatArrayOf(6 * dp, 5 * dp), 0f)
    }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(140, 140, 140); textSize = 10 * dp; fontFeatureSettings = "tnum" }
    private val labelBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.CARD; alpha = 215 }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val n = s.size
        fun label(t: String, x: Float, y: Float) = ChartLabel.draw(c, t, x, y, txt, labelBg, dp)
        var lo = Float.MAX_VALUE; var hi = -Float.MAX_VALUE
        for (i in 0 until n) if (!v[i].isNaN()) { lo = min(lo, v[i]); hi = max(hi, v[i]) }
        if (lo == Float.MAX_VALUE) return
        if (!bandLo.isNaN()) { lo = min(lo, bandLo); hi = max(hi, bandHi) }
        lo = max(0f, lo - (hi - lo) * 0.08f); hi += (hi - lo) * 0.08f + 0.5f
        val y0 = 6 * dp; val y1 = h - 14 * dp
        val tEnd = max(1f, s.t[n - 1])
        fun x(t: Float) = w * t / tEnd
        fun y(value: Float) = y1 - (y1 - y0) * (value - lo) / (hi - lo)

        if (!bandLo.isNaN()) {
            c.drawRect(0f, y(bandHi), w, y(bandLo), band)
        }
        ref?.let { if (it > 0) c.drawLine(0f, y(it), w, y(it), refP) }
        if (zoneColours && !bandLo.isNaN()) {
            // Three paths, each segment split where it crosses the band's edges
            val paths = arrayOf(Path(), Path(), Path())       // below, in, above
            fun band(value: Float) = if (value < bandLo) 0 else if (value > bandHi) 2 else 1
            for (g in ZoneSplit.pieces(s.t, v, n, bandLo, bandHi)) {
                val path = paths[band((g.v0 + g.v1) / 2)]
                path.moveTo(x(g.t0), y(g.v0)); path.lineTo(x(g.t1), y(g.v1))
            }
            below.strokeWidth = line.strokeWidth; above.strokeWidth = line.strokeWidth
            c.drawPath(paths[0], below); c.drawPath(paths[1], line); c.drawPath(paths[2], above)
        } else {
            val p = Path(); var pen = false
            for (i in 0 until n) {
                val value = v[i]
                if (value.isNaN()) { pen = false; continue }
                if (!pen) { p.moveTo(x(s.t[i]), y(value)); pen = true } else p.lineTo(x(s.t[i]), y(value))
            }
            c.drawPath(p, line)
        }
        // Light words over the line, each on a small dark backing: band or average note, range, time
        txt.textAlign = Paint.Align.RIGHT
        if (!bandLo.isNaN()) label(note, w, y(bandHi) - 3 * dp)
        ref?.let { if (it > 0) label("$note ${String.format(Locale.US, "%.1f", it)}", w, y(it) - 3 * dp) }
        txt.textAlign = Paint.Align.LEFT
        label(String.format(Locale.US, fmt, hi), 0f, y0 + 9 * dp)
        label(String.format(Locale.US, fmt, lo), 0f, y1 - 2 * dp)
        c.drawText("0:00", 0f, h - 2 * dp, txt)
        txt.textAlign = Paint.Align.RIGHT
        val te = tEnd.toLong()
        c.drawText(String.format(Locale.US, "%d:%02d", te / 3600, (te / 60) % 60), w, h - 2 * dp, txt)
    }
}

/** Elevation profile, filled. */
class AreaChart(ctx: Context, private val s: RideSeries) : View(ctx) {
    private val dp = resources.displayMetrics.density
    init {
        contentDescription = "Elevation profile of the ride" + if (!s.elevSettledT.isNaN())
            ". The first ${Math.round(s.elevSettledT / 60f).coerceAtLeast(1)} min are dashed: height was still settling." else ""
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(42, 42, 42) }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.rgb(154, 154, 154); strokeWidth = 1.5f * dp }
    private val settling = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.rgb(154, 154, 154); strokeWidth = 1.5f * dp
        pathEffect = DashPathEffect(floatArrayOf(3 * dp, 3 * dp), 0f)
    }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(140, 140, 140); textSize = 10 * dp; fontFeatureSettings = "tnum" }
    private val labelBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.CARD; alpha = 215 }
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val n = s.size
        var lo = Float.MAX_VALUE; var hi = -Float.MAX_VALUE
        for (i in 0 until n) if (!s.elev[i].isNaN()) { lo = min(lo, s.elev[i]); hi = max(hi, s.elev[i]) }
        if (lo == Float.MAX_VALUE) return
        if (hi - lo < 10) { val mid = (hi + lo) / 2; lo = mid - 5; hi = mid + 5 }
        val tEnd = max(1f, s.t[n - 1])
        fun x(t: Float) = w * t / tEnd
        fun y(e: Float) = h - 2 * dp - (h - 6 * dp) * (e - lo) / (hi - lo)
        val top = Path(); var started = false; var lastX = 0f; var firstX = 0f
        // The edge in two parts: dashed while the height was still settling, solid after
        val early = Path(); val late = Path(); var penE = false; var penL = false
        val settledT = s.elevSettledT
        for (i in 0 until n) {
            val e = s.elev[i]; if (e.isNaN()) continue
            val px = x(s.t[i]); val py = y(e)
            if (!started) { top.moveTo(px, py); firstX = px; started = true } else top.lineTo(px, py)
            lastX = px
            val isEarly = !settledT.isNaN() && s.t[i] <= settledT
            if (isEarly || (!settledT.isNaN() && !penL)) { if (!penE) { early.moveTo(px, py); penE = true } else early.lineTo(px, py) }
            if (!isEarly) { if (!penL) { late.moveTo(px, py); penL = true } else late.lineTo(px, py) }
        }
        val area = Path(top).apply { lineTo(lastX, h); lineTo(firstX, h); close() }
        c.drawPath(area, fill); c.drawPath(early, settling); c.drawPath(late, edge)
        txt.textAlign = Paint.Align.LEFT
        ChartLabel.draw(c, Units.height0(hi.toDouble()), 2 * dp, 10 * dp, txt, labelBg, dp)
        ChartLabel.draw(c, Units.height0(lo.toDouble()), 2 * dp, h - 4 * dp, txt, labelBg, dp)
        // A very small mark under the settling stretch
        if (!settledT.isNaN()) {
            val xs = x(settledT)
            txt.textAlign = Paint.Align.RIGHT
            if (xs > 50 * dp) ChartLabel.draw(c, "settling", xs - 2 * dp, h - 4 * dp, txt, labelBg, dp)
        }
    }
}

/** Your track, north up: start ring, finish square, N marker and a scale bar. */
class TrackView(ctx: Context, private val s: RideSeries) : View(ctx) {
    private val dp = resources.displayMetrics.density
    init { contentDescription = "Map of the ride's track, north up, with start and finish marked" }
    private val bg = Paint().apply { color = Color.rgb(12, 12, 12) }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.rgb(176, 176, 176); strokeWidth = 2 * dp
        strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.rgb(160, 160, 160); strokeWidth = 1.5f * dp }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(150, 150, 150); textSize = 11 * dp; fontFeatureSettings = "tnum" }
    private val scaleP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(150, 150, 150); strokeWidth = 1.5f * dp }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        c.drawRoundRect(0f, 0f, w, h, 8 * dp, 8 * dp, bg)
        val idx = (0 until s.size).filter { !s.lat[it].isNaN() && !s.lon[it].isNaN() }
        if (idx.size < 2) return
        val lat0 = s.lat[idx[0]]; val k = cos(Math.toRadians(lat0))
        val xs = idx.map { ((s.lon[it] - s.lon[idx[0]]) * k * 111_320).toFloat() }
        val ys = idx.map { ((s.lat[it] - lat0) * 110_540).toFloat() }
        val minX = xs.min(); val maxX = xs.max(); val minY = ys.min(); val maxY = ys.max()
        // Room for the N marker at the top and the scale bar at the bottom.
        val padX = 14 * dp; val padTop = 26 * dp; val padBottom = 28 * dp
        val sc = min((w - 2 * padX) / max(50f, maxX - minX), (h - padTop - padBottom) / max(50f, maxY - minY))
        val ox = (w - (maxX - minX) * sc) / 2
        val oy = padBottom + ((h - padTop - padBottom) - (maxY - minY) * sc) / 2
        fun px(x: Float) = ox + (x - minX) * sc
        fun py(y: Float) = h - (oy + (y - minY) * sc)
        val p = Path().apply { moveTo(px(xs[0]), py(ys[0])); for (i in 1 until xs.size) lineTo(px(xs[i]), py(ys[i])) }
        c.drawPath(p, line)

        // Start: ring. Finish: square (drawn after, so a loop shows both).
        c.drawCircle(px(xs[0]), py(ys[0]), 4.5f * dp, mark)
        val ex = px(xs.last()); val ey = py(ys.last()); val r = 3.5f * dp
        c.drawRect(ex - r, ey - r, ex + r, ey + r, mark)

        // North marker, top right
        txt.textAlign = Paint.Align.CENTER
        val nx = w - 16 * dp; val ny = 8 * dp
        val arrow = Path().apply { moveTo(nx, ny); lineTo(nx - 4 * dp, ny + 8 * dp); lineTo(nx + 4 * dp, ny + 8 * dp); close() }
        c.drawPath(arrow, scaleP)
        c.drawText("N", nx, ny + 19 * dp, txt)

        // Scale bar, bottom left: a round distance of at most about a third of the width
        val metresPerPx = 1f / sc
        val maxM = (w * 0.33f) * metresPerPx
        // Round lengths in the chosen unit: metres and km, or feet and miles
        val ft = Units.M_PER_FT.toFloat(); val mi = Units.M_PER_MI.toFloat()
        val nice: List<Pair<Float, String>> = if (Units.miles) listOf(50f, 100f, 200f, 500f, 1000f, 2000f).map { it * ft to "${it.toInt()} ft" } +
                listOf(0.5f, 1f, 2f, 5f, 10f, 20f).map { it * mi to (if (it < 1f) "0.5 mi" else "${it.toInt()} mi") }
            else listOf(10f, 20f, 50f, 100f, 200f, 500f).map { it to "${it.toInt()} m" } +
                listOf(1f, 2f, 5f, 10f, 20f, 50f).map { it * 1000 to "${it.toInt()} km" }
        val (m, mLabel) = nice.lastOrNull { it.first <= maxM } ?: nice[0]
        val barW = m * sc
        val bx = 12 * dp; val by = h - 12 * dp
        c.drawLine(bx, by, bx + barW, by, scaleP)
        c.drawLine(bx, by - 4 * dp, bx, by + 1 * dp, scaleP)
        c.drawLine(bx + barW, by - 4 * dp, bx + barW, by + 1 * dp, scaleP)
        txt.textAlign = Paint.Align.LEFT
        c.drawText(mLabel, bx + barW + 6 * dp, by + 3 * dp, txt)

        // Key, bottom right
        txt.textAlign = Paint.Align.RIGHT
        c.drawText("\u25CB start   \u25A1 finish", w - 10 * dp, by + 3 * dp, txt)
    }
}

/** A small chart word on a dark rounded backing, so a line passing behind it doesn't hide it. Uses [paint]'s alignment. */
object ChartLabel {
    fun draw(c: Canvas, text: String, x: Float, baseline: Float, paint: Paint, bg: Paint, dp: Float) {
        val w = paint.measureText(text)
        val left = when (paint.textAlign) { Paint.Align.RIGHT -> x - w; Paint.Align.CENTER -> x - w / 2; else -> x }
        val fm = paint.fontMetrics
        c.drawRoundRect(left - 2 * dp, baseline + fm.ascent - 1 * dp, left + w + 2 * dp, baseline + fm.descent + 1 * dp, 3 * dp, 3 * dp, bg)
        c.drawText(text, x, baseline, paint)
    }
}
