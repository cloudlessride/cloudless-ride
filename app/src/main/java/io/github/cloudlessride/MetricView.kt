package io.github.cloudlessride

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.view.View
import kotlin.math.min

/**
 * One number on the handlebar screen, drawn by hand (no layout files, no libraries):
 * a shape icon and small label, the big number, and for some metrics a zone bar,
 * a trend arrow or a slope wedge.
 */
class MetricView(ctx: Context, val kind: Kind) : View(ctx) {

    /**
     * Every tile there is. title: name on the Display screen. needs: a sensor role whose
     * absence leaves the tile at "--" (shown anyway), or null. New sensors (a power meter)
     * add kinds here.
     */
    enum class Kind(private val fixedLabel: String, val template: String, val title: String, val needs: String? = null) {
        HR("HEART RATE", "188", "Heart rate", SensorStore.HR),
        CADENCE("CADENCE", "188", "Cadence", SensorStore.CAD),
        SPEED("KM/H", "88.8", "Speed"),
        CLIMB("CLIMB", "+88%", "Gradient (with elevation)"),
        TIME("TIME", "8:88:88", "Ride time"),
        DISTANCE("KM", "188.8", "Distance (and route map)"),
        AVG_SPEED("AVG KM/H", "88.8", "Average speed"),
        MOVING("MOVING", "8:88:88", "Moving time"),
        ASCENT("CLIMBED M", "8888", "Total climb"),
        ELEVATION("ELEVATION M", "8888", "Elevation"),
        AVG_HR("AVG HR", "188", "Average heart rate", SensorStore.HR),
        CLOCK("CLOCK", "88:88", "Time of day");

        /** Label on the tile, in the chosen units (km or miles, metres or feet). */
        val label: String get() = when (this) {
            SPEED -> Units.SPEED
            DISTANCE -> Units.DIST
            AVG_SPEED -> "AVG ${Units.SPEED}"
            ASCENT -> "CLIMBED ${Units.HEIGHT}"
            ELEVATION -> "ELEVATION ${Units.HEIGHT}"
            else -> fixedLabel
        }

        /** Numbers that share one size on the grid (times and distance fit their own cell). */
        val sharesSize get() = this !in setOf(TIME, MOVING, CLOCK, DISTANCE)
    }

    private val dp = resources.displayMetrics.density
    var label = kind.label
        set(v) { field = v; invalidate() }

    // What is shown
    private var text = "--"
    private var color = Color.WHITE
    private var dim = false
    var hidden = false
        set(v) { field = v; invalidate() }

    // Extras
    var trend = 0                 // -1 falling, 0 steady, 1 rising (speed, cadence)
    var gradePct: Double? = null  // slope wedge (climb)
    var zoneLow = 0               // zone bar (heart rate, cadence)
    var zoneHigh = 0
    var zoneValue: Int? = null
    var subText: String? = null   // small line at the bottom centre (elevation, goal progress)
    var goalFraction: Float? = null  // thin goal bar along the very bottom
    // DISTANCE with a route loaded: map behind, km ridden bottom left, route status bottom right
    var routeMode = false
    var routeText: String? = null
    var northUp = false
    var preview = false           // not riding: whole route, no position
    // DISTANCE while riding without a route: your own track, faint, behind the number
    var trackMode = false
    // DISTANCE while riding: direction of travel (degrees from north) for the compass letter and north arrow
    var heading: Float? = null
    var headingFresh = false      // false: slow or stopped, the last direction, dimmed
    private val northPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(230, 230, 230) }
    private val headingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(200, 200, 200); textAlign = Paint.Align.RIGHT; typeface = Typeface.DEFAULT_BOLD
    }

    // Keeps the last value (and its dot or wedge) for 5 s on a short sensor dropout, dimmed.
    private var lastText: String? = null
    private var lastColor = Color.WHITE
    private var lastZone: Int? = null
    private var lastGrade: Double? = null
    private var lastAt = 0L

    /** Shown alone and large (tap-to-focus): draws a thin frame and a hint. */
    var focusedMode = false
        set(v) { field = v; invalidate() }

    /** Forget held values, so a new ride never shows the previous ride's numbers. */
    fun reset() {
        lastText = null; lastZone = null; lastGrade = null; lastAt = 0L
        text = "--"; color = Color.WHITE; dim = false; zoneValue = null; gradePct = null; trend = 0; subText = null
        goalFraction = null
        invalidate()
    }

    /** Fix the number size, so all cells in a group can share one size. */
    var valueSizePx = 0f
    fun fittingSize(w: Int, h: Int): Float {
        val p = Paint(valuePaint).apply { textSize = 100f }
        val byWidth = w * 0.84f / p.measureText(kind.template) * 100f
        return min(byWidth, h * 0.55f)
    }

    fun show(value: String?, valueColor: Int, nowMs: Long, zone: Int? = null, grade: Double? = null) {
        if (value != null) {
            text = value; color = valueColor; dim = false
            zoneValue = zone; gradePct = grade
            lastText = value; lastColor = valueColor; lastZone = zone; lastGrade = grade; lastAt = nowMs
        } else if (lastText != null && nowMs - lastAt < 5000) {
            text = lastText!!; color = lastColor; dim = true
            zoneValue = lastZone; gradePct = lastGrade
        } else {
            text = "--"; color = Color.rgb(110, 110, 110); dim = false   // grey: nothing measured
            zoneValue = null; gradePct = null
        }
        // For screen readers: "Heart rate 124, in zone"
        val where = when {
            zoneHigh <= 0 || text == "--" -> ""
            color == Zones.BLUE -> ", below zone"
            color == Zones.AMBER -> ", above zone"
            else -> ", in zone"
        }
        val dir = heading?.let { ", heading ${Direction.spoken(it)}" } ?: ""
        contentDescription = "${kind.title} ${if (text == "--") "no reading" else text}$where$dir"
        invalidate()
    }

    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
        fontFeatureSettings = "tnum"   // equal width digits, numbers don't jump sideways
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(150, 150, 150); textSize = 13 * dp
    }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(150, 150, 150); style = Paint.Style.STROKE
        strokeWidth = 2f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(150, 150, 150) }
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(70, 70, 70); style = Paint.Style.STROKE }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(110, 110, 110); textAlign = Paint.Align.CENTER }
    private val trendPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(190, 190, 190); textAlign = Paint.Align.CENTER; fontFeatureSettings = "tnum"
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    // Each tile is a card with rounded corners; everything inside is clipped to it.
    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(20, 20, 20) }
    private val cardEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(46, 46, 46); style = Paint.Style.STROKE; strokeWidth = 1 * dp
    }
    private val cardClip = Path()

    override fun onDraw(c: Canvas) {
        if (focusedMode) { drawContent(c); return }
        val w = width.toFloat(); val h = height.toFloat()
        val gap = 3 * dp; val r = 12 * dp
        c.drawRoundRect(gap, gap, w - gap, h - gap, r, r, cardPaint)
        cardClip.reset()
        cardClip.addRoundRect(gap, gap, w - gap, h - gap, r, r, Path.Direction.CW)
        c.save()
        c.clipPath(cardClip)
        drawContent(c)
        c.restore()
        c.drawRoundRect(gap + dp / 2, gap + dp / 2, w - gap - dp / 2, h - gap - dp / 2, r, r, cardEdge)
    }

    private fun drawContent(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        // Extras grow with the cell, so they keep up when the cell is shown alone and large.
        val k = (min(w, h) / (170 * dp)).coerceIn(1f, 2.5f)
        if (focusedMode) {
            framePaint.strokeWidth = 1 * dp
            c.drawRoundRect(dp, dp, w - dp, h - dp, 8 * dp, 8 * dp, framePaint)
            hintPaint.textSize = 12 * dp
            c.drawText("double-tap to go back", w / 2, h - 6 * dp, hintPaint)
        }

        if (routeMode) RouteMap.draw(c, w, h, k, dp, focusedMode, northUp || preview, preview)
        else if (trackMode) RouteMap.draw(c, w, h, k, dp, focusedMode, northUp, false, faint = true)

        // Icon and label, top left
        val pad = 10 * dp * k
        val icon = 18 * dp * k
        labelPaint.textSize = 13 * dp * k
        drawIcon(c, pad, pad, icon)
        c.drawText(label, pad + icon + 6 * dp * k, pad + icon * 0.8f, labelPaint)

        // Big number
        valuePaint.textSize = if (valueSizePx > 0) valueSizePx else fittingSize(width, height)
        valuePaint.color = color
        valuePaint.alpha = if (dim || hidden) 100 else 255
        val shown = if (hidden) "·" else text
        if (routeMode) {
            // Number smaller and bottom left so the map stays visible; route status bottom right.
            valuePaint.textSize *= 0.50f
            valuePaint.textAlign = Paint.Align.LEFT
            val by = h - (if (focusedMode) 30 else 8) * dp * k
            val numberW = if (preview) 0f else valuePaint.measureText(shown)
            if (!preview) c.drawText(shown, pad, by, valuePaint)
            valuePaint.textAlign = Paint.Align.CENTER
            routeText?.let { t ->
                // Shrink the status until it fits beside the number, never over it.
                val room = if (preview) w - 2 * pad else w - 2 * pad - numberW - 6 * dp
                subPaint.textSize = 13 * dp * k
                while (subPaint.measureText(t) > room && subPaint.textSize > 9 * dp) subPaint.textSize -= 0.5f * dp
                subPaint.textAlign = if (preview) Paint.Align.CENTER else Paint.Align.RIGHT
                c.drawText(t, if (preview) w / 2 else w - pad, by, subPaint)
                subPaint.textAlign = Paint.Align.CENTER
            }
        } else {
            val baseline = h * 0.56f + valuePaint.textSize * 0.35f
            c.drawText(shown, w / 2, baseline, valuePaint)
        }

        // Direction, top right: compass letter and a north arrow (turned with the map when it is heading-up)
        heading?.let { deg ->
            val s = 7 * dp * k
            val cx = w - pad - s
            val cy = pad + icon / 2
            val mapTurns = (routeMode || trackMode) && !northUp
            val alpha = if (headingFresh) 255 else 110
            c.save()
            c.rotate(if (mapTurns) -deg else 0f, cx, cy)
            val p = Path().apply { moveTo(cx, cy - s * 1.2f); lineTo(cx - s * 0.7f, cy + s * 0.9f); lineTo(cx, cy + s * 0.45f); lineTo(cx + s * 0.7f, cy + s * 0.9f); close() }
            northPaint.alpha = alpha
            c.drawPath(p, northPaint)
            c.restore()
            headingPaint.textSize = 13 * dp * k; headingPaint.alpha = alpha
            c.drawText(Direction.compass(deg), cx - s * 1.6f, cy + headingPaint.textSize * 0.35f, headingPaint)
        }

        // Trend arrow: a filled triangle in the top right corner, clear of the number
        if (trend != 0 && !hidden) {
            val s = 8 * dp * k
            val cx = w - pad - s
            val cy = pad + icon / 2
            val p = Path()
            if (trend > 0) { p.moveTo(cx - s, cy + s * 0.6f); p.lineTo(cx + s, cy + s * 0.6f); p.lineTo(cx, cy - s * 0.8f) }
            else { p.moveTo(cx - s, cy - s * 0.6f); p.lineTo(cx + s, cy - s * 0.6f); p.lineTo(cx, cy + s * 0.8f) }
            p.close()
            trendPaint.alpha = if (dim) 100 else 230
            c.drawPath(p, trendPaint)
        }

        // Zone bar: thin line, blue below / white in zone / amber above, dot = now
        subText?.let { t ->
            subPaint.textSize = 17 * dp * k
            // Shrink to fit the cell width; sit above the zone bar when there is one.
            while (subPaint.measureText(t) > w * 0.92f && subPaint.textSize > 9 * dp) subPaint.textSize -= 0.5f * dp
            val above = if (zoneHigh > 0) (if (focusedMode) 42 else 24) else (if (focusedMode) 36 else 15)   // clear of the goal bar
            c.drawText(t, w / 2, h - above * dp * k, subPaint)
        }
        goalFraction?.let { f ->
            // Enlarged: sit above the "double-tap to go back" hint, not across it.
            val y = if (focusedMode) h - 24 * dp else h - 8 * dp * k   // inside the card's edge
            val x0 = w * 0.08f; val x1 = w * 0.92f
            barPaint.strokeWidth = 3 * dp * k
            barPaint.color = Color.rgb(51, 51, 51); barPaint.alpha = 255
            c.drawLine(x0, y, x1, y, barPaint)
            barPaint.color = Color.rgb(204, 204, 204)
            if (f > 0f) c.drawLine(x0, y, x0 + (x1 - x0) * f, y, barPaint)
        }

        if (zoneHigh > 0) {
            val x0 = w * 0.12f; val x1 = w * 0.88f
            val y = h - (if (focusedMode) 28 else 12) * dp * k
            val lo = zoneLow - 25f; val hi = zoneHigh + 25f
            fun xOf(v: Float) = x0 + (x1 - x0) * ((v - lo) / (hi - lo)).coerceIn(0f, 1f)
            barPaint.strokeWidth = 3 * dp * k
            barPaint.color = Zones.BLUE; barPaint.alpha = 110
            c.drawLine(x0, y, xOf(zoneLow.toFloat()), y, barPaint)
            barPaint.color = Color.WHITE; barPaint.alpha = 110
            c.drawLine(xOf(zoneLow.toFloat()), y, xOf(zoneHigh.toFloat()), y, barPaint)
            barPaint.color = Zones.AMBER; barPaint.alpha = 110
            c.drawLine(xOf(zoneHigh.toFloat()), y, x1, y, barPaint)
            zoneValue?.let { v ->
                if (v > 0) {
                    barPaint.color = Color.WHITE; barPaint.alpha = if (dim) 100 else 255
                    c.drawCircle(xOf(v.toFloat()), y, 5 * dp * k, barPaint)
                }
            }
        }

        // Slope wedge, top right: tilts with the climb (drawn 3x steeper so it's visible)
        if (kind == Kind.CLIMB && !hidden) gradePct?.let { g ->
            val base = 36 * dp * k
            val x1 = w - pad; val x0 = x1 - base
            val y0 = pad + icon
            // Capped so a steep climb never pokes out of the top of the cell.
            val maxUp = min(base * 0.8f, y0 - 2 * dp)
            val rise = (base * 3 * g / 100).toFloat().coerceIn(-base * 0.8f, maxUp)
            val p = Path().apply {
                if (rise >= 0) { moveTo(x0, y0); lineTo(x1, y0); lineTo(x1, y0 - rise) }
                else { moveTo(x0, y0 + rise); lineTo(x0, y0); lineTo(x1, y0) }
                close()
            }
            fillPaint.alpha = 160
            c.drawPath(p, fillPaint)
            fillPaint.alpha = 255
        }
    }

    /** Simple shapes in a 24 x 24 box, scaled to the icon size. */
    private fun drawIcon(c: Canvas, x: Float, y: Float, size: Float) {
        c.save()
        c.translate(x, y)
        c.scale(size / 24f, size / 24f)
        iconPaint.strokeWidth = 2f
        val p = Path()
        when (kind) {
            Kind.HR -> {
                p.moveTo(12f, 21f)
                p.cubicTo(12f, 21f, 3f, 14.5f, 3f, 8.5f)
                p.cubicTo(3f, 5.5f, 5.5f, 3.5f, 8f, 3.5f)
                p.cubicTo(9.8f, 3.5f, 11.2f, 4.5f, 12f, 6f)
                p.cubicTo(12.8f, 4.5f, 14.2f, 3.5f, 16f, 3.5f)
                p.cubicTo(18.5f, 3.5f, 21f, 5.5f, 21f, 8.5f)
                p.cubicTo(21f, 14.5f, 12f, 21f, 12f, 21f)
                p.close()
                c.drawPath(p, fillPaint)
            }
            Kind.CADENCE -> {           // chainring, crank arm and pedal
                c.drawCircle(10f, 10f, 6f, iconPaint)
                c.drawCircle(10f, 10f, 1.5f, fillPaint)
                c.drawLine(10f, 10f, 18f, 18f, iconPaint)
                c.drawLine(15.5f, 20.5f, 20.5f, 15.5f, iconPaint)
            }
            Kind.SPEED -> {             // gauge with needle
                p.addArc(3f, 7f, 21f, 25f, 180f, 180f)
                c.drawPath(p, iconPaint)
                c.drawLine(12f, 16f, 17f, 9.5f, iconPaint)
            }
            Kind.CLIMB -> {             // slope
                p.moveTo(3f, 19f); p.lineTo(21f, 19f); p.lineTo(21f, 6f); p.close()
                c.drawPath(p, fillPaint)
            }
            Kind.TIME -> {              // stopwatch
                c.drawCircle(12f, 13.5f, 7.5f, iconPaint)
                c.drawLine(12f, 13.5f, 12f, 9f, iconPaint)
                c.drawLine(10f, 3f, 14f, 3f, iconPaint)
                c.drawLine(12f, 3f, 12f, 6f, iconPaint)
            }
            Kind.DISTANCE -> {          // route between two points
                p.moveTo(5f, 19f); p.cubicTo(5f, 10f, 19f, 14f, 19f, 5f)
                c.drawPath(p, iconPaint)
                c.drawCircle(5f, 19f, 2.2f, fillPaint)
                c.drawCircle(19f, 5f, 2.2f, fillPaint)
            }
            Kind.AVG_SPEED -> {         // gauge with a level bar (average)
                p.addArc(3f, 7f, 21f, 25f, 180f, 180f)
                c.drawPath(p, iconPaint)
                c.drawLine(7f, 14f, 17f, 14f, iconPaint)
            }
            Kind.MOVING -> {            // stopwatch with a forward arrow
                c.drawCircle(11f, 13.5f, 7f, iconPaint)
                c.drawLine(11f, 13.5f, 11f, 9.5f, iconPaint)
                c.drawLine(9f, 3.5f, 13f, 3.5f, iconPaint)
                c.drawLine(19f, 17f, 23f, 17f, iconPaint)
                c.drawLine(21f, 15f, 23f, 17f, iconPaint); c.drawLine(21f, 19f, 23f, 17f, iconPaint)
            }
            Kind.ASCENT -> {            // up arrow over a hill
                p.moveTo(2f, 21f); p.lineTo(9f, 12f); p.lineTo(13f, 17f); p.lineTo(16f, 14f); p.lineTo(22f, 21f); p.close()
                c.drawPath(p, fillPaint)
                c.drawLine(18f, 10f, 18f, 3f, iconPaint)
                c.drawLine(15.5f, 5.5f, 18f, 3f, iconPaint); c.drawLine(20.5f, 5.5f, 18f, 3f, iconPaint)
            }
            Kind.ELEVATION -> {         // mountain with a level line
                p.moveTo(2f, 20f); p.lineTo(10f, 7f); p.lineTo(14f, 13f); p.lineTo(17f, 9f); p.lineTo(22f, 20f); p.close()
                c.drawPath(p, iconPaint)
                c.drawLine(1f, 23f, 23f, 23f, iconPaint)
            }
            Kind.AVG_HR -> {            // heart outline with a level bar
                p.moveTo(12f, 21f)
                p.cubicTo(12f, 21f, 3f, 14.5f, 3f, 8.5f)
                p.cubicTo(3f, 5.5f, 5.5f, 3.5f, 8f, 3.5f)
                p.cubicTo(9.8f, 3.5f, 11.2f, 4.5f, 12f, 6f)
                p.cubicTo(12.8f, 4.5f, 14.2f, 3.5f, 16f, 3.5f)
                p.cubicTo(18.5f, 3.5f, 21f, 5.5f, 21f, 8.5f)
                p.cubicTo(21f, 14.5f, 12f, 21f, 12f, 21f)
                p.close()
                c.drawPath(p, iconPaint)
                c.drawLine(7f, 11f, 17f, 11f, iconPaint)
            }
            Kind.CLOCK -> {             // clock face
                c.drawCircle(12f, 12f, 9f, iconPaint)
                c.drawLine(12f, 12f, 12f, 6.5f, iconPaint)
                c.drawLine(12f, 12f, 16f, 14f, iconPaint)
            }
        }
        c.restore()
    }
}

/** Hairline along the bottom: progress toward today's distance goal. */
class ProgressLine(ctx: Context) : View(ctx) {
    /** What the line measures, shown as a small icon at its left: the first goal, the route, or the plan's long ride. */
    enum class Kind(val words: String) { GOAL("Goal"), ROUTE("Route"), PLAN("Long ride") }
    var kind = Kind.PLAN
        set(v) { if (field != v) { field = v; invalidate() } }
    var fraction = 0f
        set(v) {
            field = v.coerceIn(0f, 1f); invalidate()
            contentDescription = "${kind.words} progress ${(field * 100).toInt()} percent"
        }
    private val dp = resources.displayMetrics.density
    private val track = Paint().apply { color = Color.rgb(34, 34, 34) }
    private val fill = Paint().apply { color = Color.rgb(200, 200, 200) }
    private val icon = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(170, 170, 170); style = Paint.Style.STROKE; strokeWidth = 1.5f * dp; strokeCap = Paint.Cap.ROUND
    }
    override fun onDraw(c: Canvas) {
        val h = height.toFloat(); val s = h            // icon box
        val cy = h / 2
        when (kind) {
            Kind.GOAL -> { c.drawCircle(s / 2, cy, s * 0.38f, icon); c.drawCircle(s / 2, cy, s * 0.12f, icon) }
            Kind.ROUTE -> { c.drawLine(s * 0.15f, h * 0.8f, s * 0.5f, h * 0.35f, icon); c.drawLine(s * 0.5f, h * 0.35f, s * 0.85f, h * 0.65f, icon) }
            Kind.PLAN -> { c.drawLine(s * 0.25f, h * 0.9f, s * 0.25f, h * 0.1f, icon); c.drawLine(s * 0.25f, h * 0.15f, s * 0.8f, h * 0.3f, icon); c.drawLine(s * 0.8f, h * 0.3f, s * 0.25f, h * 0.5f, icon) }
        }
        val x0 = s + 6 * dp; val lh = 2 * dp
        c.drawRect(x0, cy - lh / 2, width.toFloat(), cy + lh / 2, track)
        c.drawRect(x0, cy - lh / 2, x0 + (width - x0) * fraction, cy + lh / 2, fill)
    }
}

/** Small sensor status pills: a coloured dot per sensor, plus battery when known. */
class SensorPills(ctx: Context) : View(ctx) {
    private val dp = resources.displayMetrics.density
    var hrState = State.OFF; var cadState = State.OFF
    var cadBattery: Int? = null; var hrBattery: Int? = null
    var gpsState = State.OFF; var gpsLabel = "GPS"
    /** Speed sensor pill, only when one is paired. */
    var showSpd = false; var spdState = State.OFF; var spdBattery: Int? = null
    var rightText = ""
    enum class State(val color: Int) {
        OK(Color.rgb(76, 175, 80)), WAIT(Color.rgb(255, 179, 0)), BAD(Color.rgb(229, 57, 53)), OFF(Color.rgb(90, 90, 90))
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(170, 170, 170); textSize = 13 * dp }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(60, 60, 60); style = Paint.Style.STROKE; strokeWidth = 1 * dp
    }
    fun refresh() = invalidate()

    override fun onDraw(c: Canvas) {
        var x = 2 * dp
        val cy = height / 2f
        fun pill(name: String, s: State, battery: Int?) {
            val label = if (battery != null) "$name  $battery%" else name
            val w = 22 * dp + text.measureText(label)
            c.drawRoundRect(x, cy - 11 * dp, x + w, cy + 11 * dp, 11 * dp, 11 * dp, box)
            dot.color = s.color
            c.drawCircle(x + 11 * dp, cy, 4 * dp, dot)
            c.drawText(label, x + 19 * dp, cy + 4.5f * dp, text)
            x += w + 8 * dp
        }
        pill("HR", hrState, hrBattery)
        pill("CAD", cadState, cadBattery)
        if (showSpd) pill("SPD", spdState, spdBattery)
        pill(gpsLabel, gpsState, null)
        // The right-hand text only if it fits beside the pills.
        if (rightText.isNotEmpty() && x + text.measureText(rightText) + 4 * dp < width) {
            text.textAlign = Paint.Align.RIGHT
            c.drawText(rightText, width - 2 * dp, cy + 4.5f * dp, text)
            text.textAlign = Paint.Align.LEFT
        }
    }

    companion object {
        /**
         * GPS light from the latest fix: green within 10 m, amber 10 to 25 m,
         * red worse than 25 m or no fix for 5 s, amber while searching, grey when GPS is off.
         */
        fun gpsState(accuracyM: Float?, ageMs: Long, active: Boolean): State = when {
            !active -> State.OFF
            accuracyM == null -> State.WAIT   // searching
            ageMs > 5000 -> State.BAD
            accuracyM <= 10f -> State.OK
            accuracyM <= 25f -> State.WAIT
            else -> State.BAD
        }

        fun stateOf(status: String) = when {
            status == "connected" -> State.OK
            status == "off" -> State.OFF
            status.contains("failed") || status.contains("no data") || status.contains("Bluetooth off") -> State.BAD
            else -> State.WAIT
        }
    }
}
