package io.github.cloudlessride

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Shared look for every screen, matching the ride screen's tiles:
 * near-black cards with a thin border, white words, grey for quiet text.
 * Colour has one job each: blue = below your zone, amber = above it or a warning.
 * Controls are white labels on bordered surfaces (never blue).
 */
object Ui {
    val CARD = Color.rgb(20, 20, 20)          // #141414, as the ride screen tiles
    val EDGE = Color.rgb(46, 46, 46)          // #2E2E2E
    val QUIET = Color.rgb(138, 138, 138)
    val SOFT = Color.rgb(200, 200, 200)

    private fun dp(ctx: Context) = ctx.resources.displayMetrics.density

    /** Card background: fill, 1 dp border, rounded corners. */
    fun cardBg(ctx: Context, radiusDp: Float = 12f, fill: Int = CARD, edge: Int = EDGE): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = radiusDp * dp(ctx); setColor(fill); setStroke(dp(ctx).toInt().coerceAtLeast(1), edge)
        }

    fun text(ctx: Context, s: String, size: Float, color: Int = Color.WHITE, bold: Boolean = false) = TextView(ctx).apply {
        text = s; textSize = size; setTextColor(color)
        typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        fontFeatureSettings = "tnum"
    }

    /** A number over a small grey label in a rounded box, as the ride summary's tiles. [fill] lighter inside a card. */
    fun statTile(ctx: Context, value: String, label: String, valueSize: Float = 24f, fill: Int = Color.rgb(21, 21, 21)) =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val d = dp(ctx)
            background = GradientDrawable().apply { cornerRadius = 10 * d; setColor(fill) }
            setPadding((10 * d).toInt(), (6 * d).toInt(), (10 * d).toInt(), (6 * d).toInt())
            addView(text(ctx, value, valueSize, bold = true)); addView(text(ctx, label, 12f, QUIET))
        }

    /** A vertical card to put rows of text in. */
    fun card(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = cardBg(ctx)
        val p = (12 * dp(ctx)).toInt()
        setPadding(p, p, p, p)
    }

    fun cardParams(ctx: Context, top: Int = 8) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = (top * dp(ctx)).toInt()
        }

    /** Section title: small grey capitals above a group of cards. */
    fun section(ctx: Context, s: String) = text(ctx, s.uppercase(), 12f, QUIET, bold = true).apply {
        setPadding(0, (18 * dp(ctx)).toInt(), 0, (2 * dp(ctx)).toInt())
    }

    /**
     * A control: white label on a bordered pill, with ▾ (opens a choice) or › (opens a screen).
     * selected = filled, for the current choice in a row of choices.
     */
    fun pill(ctx: Context, label: String, trailing: String? = "\u25BE", selected: Boolean = false, onClick: () -> Unit) =
        TextView(ctx).apply {
            val d = dp(ctx)
            text = if (trailing != null) "$label  $trailing" else label
            textSize = 15f; setTextColor(if (selected) Color.BLACK else Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_VERTICAL
            minHeight = (44 * d).toInt()
            setPadding((14 * d).toInt(), 0, (14 * d).toInt(), 0)
            background = cardBg(ctx, 22f, if (selected) SOFT else CARD, if (selected) SOFT else Color.rgb(90, 90, 90))
            isClickable = true
            setOnClickListener { onClick() }
        }

    /** Pills in a row that wraps onto the next line whenever they run out of width (long names, large fonts). */
    fun pillRow(ctx: Context, pills: List<View>): View = Flow(ctx, (8 * dp(ctx)).toInt()).apply { pills.forEach { addView(it) } }

    /** Lays children left to right, starting a new line when the next one doesn't fit. */
    class Flow(ctx: Context, private val gap: Int) : ViewGroup(ctx) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val maxW = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
            var x = 0; var y = gap; var lineH = 0
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                c.measure(MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                if (x > 0 && x + c.measuredWidth > maxW) { x = 0; y += lineH + gap; lineH = 0 }
                x += c.measuredWidth + gap; lineH = maxOf(lineH, c.measuredHeight)
            }
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), y + lineH + paddingTop + paddingBottom)
        }
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val maxW = r - l - paddingLeft - paddingRight
            var x = 0; var y = gap; var lineH = 0
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                if (x > 0 && x + c.measuredWidth > maxW) { x = 0; y += lineH + gap; lineH = 0 }
                c.layout(paddingLeft + x, paddingTop + y, paddingLeft + x + c.measuredWidth, paddingTop + y + c.measuredHeight)
                x += c.measuredWidth + gap; lineH = maxOf(lineH, c.measuredHeight)
            }
        }
    }

    /** A card row you tap: optional small icon, label, optional second line, and › when it opens another screen or list. */
    fun row(ctx: Context, label: String, sub: String? = null, icon: Icon? = null, chevron: Boolean = true, onClick: () -> Unit): View {
        val d = dp(ctx)
        return LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = cardBg(ctx)
            minimumHeight = (56 * d).toInt()
            setPadding((14 * d).toInt(), (8 * d).toInt(), (14 * d).toInt(), (8 * d).toInt())
            isClickable = true
            setOnClickListener { onClick() }
            contentDescription = listOfNotNull(label, sub).joinToString(", ")
            if (icon != null) addView(IconView(ctx, icon), LinearLayout.LayoutParams((24 * d).toInt(), (24 * d).toInt())
                .apply { rightMargin = (14 * d).toInt() })
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(ctx, label, 16f, bold = true))
                if (sub != null) addView(text(ctx, sub, 13f, QUIET))
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (chevron) addView(text(ctx, "\u203A", 22f, QUIET))
        }
    }

    /**
     * The same frame on every secondary screen: ← back, the title, and an optional ⓘ that opens
     * the background explanations. Returns the scrolling body to fill.
     */
    fun screen(a: Activity, title: String, info: (() -> String)? = null): LinearLayout {
        val d = dp(a)
        val body = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        val header = LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(a).apply {
                text = "\u2190"; textSize = 24f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
                contentDescription = "Back"
                isClickable = true; setOnClickListener { a.finish() }
            }, LinearLayout.LayoutParams((48 * d).toInt(), (48 * d).toInt()))
            addView(text(a, title, 20f, bold = true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (info != null) addView(TextView(a).apply {
                text = "\u24D8"; textSize = 22f; setTextColor(SOFT); gravity = Gravity.CENTER
                contentDescription = "More information"
                isClickable = true
                setOnClickListener { infoSheet(a, title, info()) }
            }, LinearLayout.LayoutParams((48 * d).toInt(), (48 * d).toInt()))
        }
        val root = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            addView(header)
            addView(ScrollView(a).apply {
                addView(body)
                setPadding((14 * d).toInt(), 0, (14 * d).toInt(), 0)
                clipToPadding = false
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            setOnApplyWindowInsetsListener { v, insets ->
                val b = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding((4 * d).toInt(), b.top + (4 * d).toInt(), (4 * d).toInt(), b.bottom + (8 * d).toInt())
                insets
            }
        }
        a.setContentView(root)
        return body
    }

    /** Background explanations, behind ⓘ. */
    fun infoSheet(ctx: Context, title: String, text: String) {
        AlertDialog.Builder(ctx).setTitle(title).setMessage(text).setPositiveButton("OK", null).show()
    }

    /** A thin three-part bar: below / in / above a zone, as shares of the time measured. */
    class ZoneStrip(ctx: Context, private val below: Long, private val inside: Long, private val above: Long) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val clip = Path()
        init {
            val all = below + inside + above
            contentDescription = if (all > 0) "Heart rate in zone ${inside * 100 / all} percent, below ${below * 100 / all}, above ${above * 100 / all}"
                                 else "No heart rate"
        }
        override fun onDraw(c: Canvas) {
            val all = (below + inside + above).toFloat()
            val h = height.toFloat(); val w = width.toFloat()
            if (all <= 0f) { p.color = Color.rgb(40, 40, 40); c.drawRoundRect(0f, 0f, w, h, h / 2, h / 2, p); return }
            c.save()
            clip.reset(); clip.addRoundRect(0f, 0f, w, h, h / 2, h / 2, Path.Direction.CW)
            c.clipPath(clip)
            var x = 0f
            for ((v, col) in listOf(below to Zones.BLUE, inside to Color.rgb(232, 232, 232), above to Zones.AMBER)) {
                val ww = w * v / all
                p.color = col; c.drawRect(x, 0f, x + ww, h, p); x += ww
            }
            c.restore()
        }
    }

    enum class Icon { PROGRESS, ROUTE, RIDER, SENSORS, BIKES, DISPLAY, ABOUT, CLOSE }

    /** Small monochrome icons, drawn in a 24-unit box. */
    class IconView(ctx: Context, private val icon: Icon) : View(ctx) {
        private val s = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = SOFT; style = Paint.Style.STROKE; strokeWidth = 2f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        private val f = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = SOFT }
        private val p = Path()
        override fun onDraw(c: Canvas) {
            c.save(); c.scale(width / 24f, height / 24f)
            p.reset()
            when (icon) {
                Icon.PROGRESS -> { c.drawLine(5f, 20f, 5f, 13f, s); c.drawLine(12f, 20f, 12f, 8f, s); c.drawLine(19f, 20f, 19f, 4f, s) }
                Icon.ROUTE -> {
                    p.moveTo(5f, 19f); p.cubicTo(5f, 10f, 19f, 14f, 19f, 5f); c.drawPath(p, s)
                    c.drawCircle(5f, 19f, 2.2f, f); c.drawCircle(19f, 5f, 2.2f, f)
                }
                Icon.RIDER -> { c.drawCircle(12f, 7f, 3.5f, s); p.moveTo(4.5f, 21f); p.cubicTo(5f, 14f, 19f, 14f, 19.5f, 21f); c.drawPath(p, s) }
                Icon.SENSORS -> {
                    c.drawCircle(12f, 14f, 2f, f)
                    c.drawArc(7f, 9f, 17f, 19f, 210f, 120f, false, s)
                    c.drawArc(3f, 5f, 21f, 23f, 210f, 120f, false, s)
                }
                Icon.BIKES -> {
                    c.drawCircle(6f, 16f, 4f, s); c.drawCircle(18f, 16f, 4f, s)
                    p.moveTo(6f, 16f); p.lineTo(10f, 9f); p.lineTo(15f, 9f); p.lineTo(18f, 16f); p.moveTo(10f, 9f); p.lineTo(12.5f, 16f); p.lineTo(15f, 9f)
                    c.drawPath(p, s)
                }
                Icon.DISPLAY -> {
                    c.drawRoundRect(3f, 3f, 11f, 11f, 2f, 2f, s); c.drawRoundRect(13f, 3f, 21f, 11f, 2f, 2f, s)
                    c.drawRoundRect(3f, 13f, 11f, 21f, 2f, 2f, s); c.drawRoundRect(13f, 13f, 21f, 21f, 2f, 2f, s)
                }
                Icon.ABOUT -> { c.drawCircle(12f, 12f, 9f, s); c.drawLine(12f, 11f, 12f, 17f, s); c.drawCircle(12f, 7.5f, 1.3f, f) }
                Icon.CLOSE -> { c.drawArc(4f, 5f, 20f, 21f, -60f, 300f, false, s); c.drawLine(12f, 3f, 12f, 12f, s) }   // power symbol
            }
            c.restore()
        }
    }
}
