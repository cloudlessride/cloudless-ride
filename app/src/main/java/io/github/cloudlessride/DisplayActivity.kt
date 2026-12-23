package io.github.cloudlessride

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.cloudlessride.MetricView.Kind

/**
 * Which tiles the ride screen shows, in which order, and how many (4, 6 or 8).
 * The first N tiles of the order are shown; the rest wait below the line.
 */
object TileStore {
    val COUNTS = listOf(4, 6, 8)
    private val DEFAULT = listOf(Kind.HR, Kind.CADENCE, Kind.SPEED, Kind.CLIMB, Kind.TIME, Kind.DISTANCE,
        Kind.AVG_SPEED, Kind.MOVING, Kind.ASCENT, Kind.ELEVATION, Kind.AVG_HR, Kind.CLOCK)

    private fun prefs(ctx: android.content.Context) = ctx.getSharedPreferences("display", 0)

    fun count(ctx: android.content.Context) = prefs(ctx).getInt("count", 6).takeIf { it in COUNTS } ?: 6

    /** Every tile, in the rider's order; tiles added in later versions go at the end. */
    fun order(ctx: android.content.Context): List<Kind> {
        val saved = prefs(ctx).getString("order", null)?.split(',')
            ?.mapNotNull { n -> Kind.values().firstOrNull { it.name == n } }?.distinct().orEmpty()
        return saved + (DEFAULT + Kind.values().toList()).distinct().filter { it !in saved }
    }

    fun shown(ctx: android.content.Context) = order(ctx).take(count(ctx))

    fun save(ctx: android.content.Context, count: Int, order: List<Kind>) =
        prefs(ctx).edit().putInt("count", count).putString("order", order.joinToString(",") { it.name }).apply()

    fun reset(ctx: android.content.Context) = save(ctx, 6, DEFAULT)

    /** Changes when the choice changes, so the ride screen knows to rebuild its grid. */
    fun signature(ctx: android.content.Context) = "${count(ctx)}:" + shown(ctx).joinToString(",") { it.name }
}

/** The Display screen (an app setting): layout and tile order, with a small preview. */
class DisplayActivity : Activity() {

    private val dp by lazy { resources.displayMetrics.density }
    private lateinit var body: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        body = Ui.screen(this, "Display") { displayInfo() }
        render()
    }

    private fun text(s: String, size: Float, color: Int = Color.WHITE, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setPadding(0, (3 * dp).toInt(), 0, (3 * dp).toInt())
    }

    private fun render() {
        val count = TileStore.count(this)
        val order = TileStore.order(this).toMutableList()
        body.removeAllViews()

        // Units: shown only; stored data stays metric
        Units.load(this)
        body.addView(text("DISTANCE AND SPEED", 13f, Color.GRAY, bold = true).apply { setPadding(0, (8 * dp).toInt(), 0, 0) })
        body.addView(Ui.pillRow(this, listOf(
            Ui.pill(this, "km, km/h", null, selected = !Units.miles) { Units.saveMiles(this, false); render() },
            Ui.pill(this, "miles, mph", null, selected = Units.miles) { Units.saveMiles(this, true); render() })))
        body.addView(text("HEIGHTS", 13f, Color.GRAY, bold = true).apply { setPadding(0, (12 * dp).toInt(), 0, 0) })
        body.addView(Ui.pillRow(this, listOf(
            Ui.pill(this, "metres", null, selected = !Units.feet) { Units.saveFeet(this, false); render() },
            Ui.pill(this, "feet", null, selected = Units.feet) { Units.saveFeet(this, true); render() })))

        // Number of tiles
        body.addView(text("TILES ON SCREEN", 13f, Color.GRAY, bold = true).apply { setPadding(0, (16 * dp).toInt(), 0, 0) })
        body.addView(LinearLayout(this).apply {
            for (n in TileStore.COUNTS) addView(Button(context).apply {
                text = if (n == count) "\u2713 $n" else "$n"
                setOnClickListener { TileStore.save(this@DisplayActivity, n, order); render() }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        })

        // Preview
        body.addView(text("PREVIEW", 13f, Color.GRAY, bold = true).apply { setPadding(0, (14 * dp).toInt(), 0, 0) })
        val preview = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (pair in order.take(count).chunked(2)) {
            preview.addView(LinearLayout(this).apply {
                pair.forEach { k ->
                    addView(TextView(context).apply {
                        text = k.label; textSize = 12f; setTextColor(Color.LTGRAY); gravity = Gravity.CENTER
                        background = GradientDrawable().apply {
                            cornerRadius = 8 * dp; setColor(Color.rgb(20, 20, 20)); setStroke((1 * dp).toInt(), Color.rgb(46, 46, 46))
                        }
                    }, LinearLayout.LayoutParams(0, (34 * dp).toInt(), 1f).apply { setMargins((2 * dp).toInt(), (2 * dp).toInt(), (2 * dp).toInt(), (2 * dp).toInt()) })
                }
            })
        }
        body.addView(preview, LinearLayout.LayoutParams((220 * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        })

        // Order
        body.addView(text("ORDER", 13f, Color.GRAY, bold = true).apply { setPadding(0, (14 * dp).toInt(), 0, 0) })
        body.addView(text("The first $count are shown, left to right, top to bottom. Move a tile with \u25B2 \u25BC.", 13f, Color.GRAY))
        order.forEachIndexed { i, k ->
            if (i == count) body.addView(text("\u2014 not shown \u2014", 13f, Color.GRAY).apply {
                gravity = Gravity.CENTER; setPadding(0, (8 * dp).toInt(), 0, (8 * dp).toInt())
            })
            val big = (48 * dp).toInt()
            body.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(text(if (i < count) "${i + 1}. ${k.title}" else k.title, 16f, if (i < count) Color.WHITE else Color.LTGRAY),
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(Button(context).apply {
                    text = "\u25B2"; isEnabled = i > 0; contentDescription = "Move ${k.title} up"
                    setOnClickListener { java.util.Collections.swap(order, i, i - 1); TileStore.save(this@DisplayActivity, count, order); render() }
                }, LinearLayout.LayoutParams(big, big))
                addView(Button(context).apply {
                    text = "\u25BC"; isEnabled = i < order.size - 1; contentDescription = "Move ${k.title} down"
                    setOnClickListener { java.util.Collections.swap(order, i, i + 1); TileStore.save(this@DisplayActivity, count, order); render() }
                }, LinearLayout.LayoutParams(big, big))
            })
        }
        body.addView(Button(this).apply {
            text = "Reset to default (6 tiles)"; isAllCaps = false
            setOnClickListener { TileStore.reset(this@DisplayActivity); render() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = (16 * dp).toInt()
        })
    }

    private fun displayInfo() =
        "Which tiles the ride screen shows, and in what order. The first 4, 6 or 8 in the list are shown, " +
        "left to right, top to bottom. A tile whose sensor isn't connected shows --.\n\n" +
        "While riding: double tap a tile to enlarge it, double tap again to go back. Long-press CLIMB to hide " +
        "its number. Long-press the distance tile to turn the route map north-up.\n\n" +
        "Units: distance and speed (km or miles) and heights (metres or feet: climb, elevation, GPS accuracy) " +
        "are set separately. They change only what is shown: ride files, history, backups and Health Connect " +
        "stay metric, so switching never changes your data. Wheel size is always in mm.\n\n" +
        "Response timing: wheel speed reacts fastest; GPS speed and gradient trail by a few seconds; heart rate, " +
        "especially from a wrist sensor, follows effort gradually over tens of seconds. Tap the sensor pills during " +
        "a ride to see how old each sensor's last reading is."
}
