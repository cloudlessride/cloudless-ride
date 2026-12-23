package io.github.cloudlessride

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.max
import kotlin.math.min

/**
 * Draws the route reference inside the DISTANCE cell: the planned route in grey,
 * your actual track in light grey, and you as a green dot with a heading tick.
 * Riding: centred on you, direction of travel up, about 1.5 km across (2.5 km enlarged).
 * Overview (long-press) or not riding: the whole route, north up.
 * Riding with no route ([faint]): your own track only, drawn faintly behind the big number.
 */
object RouteMap {
    private val routePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.rgb(85, 85, 85)
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.rgb(160, 160, 160)
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(76, 175, 80) }
    private val offPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Zones.AMBER }
    private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.rgb(120, 120, 120) }
    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Zones.AMBER
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(8f, 8f), 0f)
    }

    fun draw(c: Canvas, w: Float, h: Float, k: Float, dp: Float, enlarged: Boolean, overview: Boolean, preview: Boolean,
             faint: Boolean = false) {
        val route = RideState.route
        val t = RideState.track
        if (route == null && (preview || t.size < 4)) return
        val m = RideState.matcher
        val px = RideState.posX; val py = RideState.posY
        val havePos = !px.isNaN() && !preview
        val heading = if (Direction.known()) Direction.deg else 0f

        // Map area: below the label, above the numbers (faint: the whole cell under the label)
        val left = 6 * dp; val right = w - 6 * dp
        val y0 = 30 * dp * k
        val y1 = if (faint) h - 6 * dp else h - (if (enlarged) 54 else 30) * dp * k
        if (y1 - y0 < 20 * dp) return

        val scale: Float; val ox: Float; val oy: Float; val cx: Float; val cy: Float
        if (overview || !havePos) {
            // Fit the whole route
            var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
            if (route != null) for (i in 0 until route.size) {
                minX = min(minX, route.xs[i]); maxX = max(maxX, route.xs[i])
                minY = min(minY, route.ys[i]); maxY = max(maxY, route.ys[i])
            } else {
                // No route: fit your own track so far
                var i = 0
                while (i + 1 < t.size) {
                    minX = min(minX, t[i]); maxX = max(maxX, t[i]); minY = min(minY, t[i + 1]); maxY = max(maxY, t[i + 1]); i += 2
                }
            }
            if (havePos) { minX = min(minX, px); maxX = max(maxX, px); minY = min(minY, py); maxY = max(maxY, py) }
            val spanX = max(maxX - minX, 50f); val spanY = max(maxY - minY, 50f)
            scale = min((right - left) / spanX, (y1 - y0) / spanY) * 0.92f
            cx = (minX + maxX) / 2; cy = (minY + maxY) / 2
            ox = (left + right) / 2; oy = (y0 + y1) / 2
        } else {
            val viewM = if (enlarged) 2500f else 1500f
            scale = min(right - left, y1 - y0) / viewM
            cx = px; cy = py
            ox = (left + right) / 2; oy = y0 + (y1 - y0) * 0.62f    // more road ahead than behind
        }

        c.save()
        c.clipRect(left, y0, right, y1)
        if (faint) c.saveLayerAlpha(left, y0, right, y1, 90)
        val headingUp = havePos && !overview
        if (headingUp) c.rotate(-heading, ox, oy)
        fun sx(x: Float) = ox + (x - cx) * scale
        fun sy(y: Float) = oy - (y - cy) * scale

        // Planned route
        if (route != null) {
            val path = Path()
            path.moveTo(sx(route.xs[0]), sy(route.ys[0]))
            for (i in 1 until route.size) path.lineTo(sx(route.xs[i]), sy(route.ys[i]))
            routePaint.strokeWidth = (if (enlarged) 4f else 3f) * dp * k / 1.3f
            c.drawPath(path, routePaint)
            // Start (circle) and end (square)
            markPaint.strokeWidth = 1.5f * dp
            val r = 4 * dp * k
            c.drawCircle(sx(route.xs[0]), sy(route.ys[0]), r, markPaint)
            val ex = sx(route.xs[route.size - 1]); val ey = sy(route.ys[route.size - 1])
            c.drawRect(ex - r, ey - r, ex + r, ey + r, markPaint)
        }

        // Your actual track this ride
        if (!preview && t.size >= 4) {
            val tp = Path()
            tp.moveTo(sx(t[0]), sy(t[1]))
            var i = 2
            while (i + 1 < t.size) { tp.lineTo(sx(t[i]), sy(t[i + 1])); i += 2 }
            trackPaint.strokeWidth = 2.5f * dp * k / 1.3f
            c.drawPath(tp, trackPaint)
        }

        // You: dot plus a tick pointing your way; amber with a dashed line back when off the route
        if (havePos) {
            val dx = sx(px); val dy = sy(py)
            val state = m?.state
            val off = state == RouteMatcher.State.OFF || state == RouteMatcher.State.PAUSED || state == RouteMatcher.State.TO_ROUTE
            if (off && m != null && !m.distanceM.isNaN()) {
                val rad = Math.toRadians(m.bearingDeg.toDouble())
                val tx = px + (m.distanceM * Math.sin(rad)).toFloat()
                val ty = py + (m.distanceM * Math.cos(rad)).toFloat()
                guidePaint.strokeWidth = 1.5f * dp
                c.drawLine(dx, dy, sx(tx), sy(ty), guidePaint)
            }
            val p = if (off) offPaint else dotPaint
            c.save()
            c.rotate(heading, dx, dy)
            val tick = Path().apply { moveTo(dx, dy - 9 * dp * k); lineTo(dx - 4 * dp * k, dy - 2 * dp * k); lineTo(dx + 4 * dp * k, dy - 2 * dp * k); close() }
            c.drawPath(tick, p)
            c.restore()
            c.drawCircle(dx, dy, 4.5f * dp * k, p)
        }
        if (faint) c.restore()
        c.restore()
    }

    /** Short status for the bottom right of the cell. */
    fun statusText(): String? {
        val route = RideState.route ?: return null
        val m = RideState.matcher
        if (!RideState.recording || m == null)
            return "${route.name.take(18)}, ${Units.dist1(route.totalM.toDouble())}"
        fun km(mm: Float) = Units.near(mm.toDouble())
        return when (m.state) {
            RouteMatcher.State.TO_ROUTE -> if (m.distanceM.isNaN()) "finding route" else "to route ${km(m.distanceM)} ${RouteMatcher.compass(m.bearingDeg)}"
            RouteMatcher.State.ON -> "${km(m.remainingM)} left"
            RouteMatcher.State.OFF -> "off ${km(m.distanceM)} ${RouteMatcher.compass(m.bearingDeg)}"
            RouteMatcher.State.PAUSED -> "paused · ${km(m.distanceM)}"
            RouteMatcher.State.DONE -> "done"
        }
    }
}
