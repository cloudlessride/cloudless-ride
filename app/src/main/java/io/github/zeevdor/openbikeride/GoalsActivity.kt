package io.github.zeevdor.openbikeride

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/**
 * Goals for the next ride: every goal with an on/off switch and a value.
 * Changes are kept at once and stay until changed (last used goals).
 * Named sets can be saved and loaded; "Plan: next long ride" is always there.
 */
class GoalsActivity : Activity() {

    private val dp by lazy { resources.displayMetrics.density }
    private lateinit var body: LinearLayout
    private lateinit var set: GoalSet

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Zones.load(this)
        set = GoalStore.current(this)
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(body)
            setOnApplyWindowInsetsListener { v, insets ->
                val b = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding((14 * dp).toInt(), b.top + (10 * dp).toInt(), (14 * dp).toInt(), b.bottom + (10 * dp).toInt())
                insets
            }
        })
        render()
    }

    private var summaryLine: TextView? = null

    /** Keep the change, and refresh the summary line under the title at once. */
    private fun save() {
        GoalStore.saveCurrent(this, set)
        summaryLine?.text = summaryText()
    }

    private fun summaryText() = if (set.active.isEmpty()) "No goals: a free ride." else set.shortText()

    private fun text(s: String, size: Float, color: Int = Color.WHITE, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        fontFeatureSettings = "tnum"
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label; setOnClickListener { onClick() }
    }

    private fun render() {
        body.removeAllViews()
        body.addView(text("← Back", 17f, Color.LTGRAY).apply {
            setPadding(0, (6 * dp).toInt(), (24 * dp).toInt(), (10 * dp).toInt())
            setOnClickListener { finish() }
        })
        body.addView(text("GOALS FOR THE NEXT RIDE", 20f, bold = true))
        summaryLine = text(summaryText(), 15f, Color.LTGRAY).apply {
            setPadding(0, (4 * dp).toInt(), 0, (10 * dp).toInt())
        }
        body.addView(summaryLine)

        // Sets
        body.addView(LinearLayout(this).apply {
            addView(button("Load set") { loadSet() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(button("Save as set") { saveSet() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        })

        for (g in set.goals) body.addView(goalRow(g))

        body.addView(button("Clear all goals") {
            set.goals.forEach { it.on = false }; save(); render()
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = (12 * dp).toInt(); bottomMargin = (12 * dp).toInt()
        })
        body.addView(text("The first goal that is on drives the progress line at the bottom of the ride screen. " +
            "Halfway and reached give a short vibration; the turn-around point a long one.", 13f, Color.GRAY).apply {
            setPadding(0, (8 * dp).toInt(), 0, (16 * dp).toInt())
        })
    }

    private fun goalRow(g: Goal): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (14 * dp).toInt(), 0, (6 * dp).toInt())
        }
        val sw = Switch(this).apply {
            text = g.type.title; textSize = 17f; setTextColor(Color.WHITE)
            isChecked = g.on
            setOnCheckedChangeListener { _, on -> g.on = on; save(); render() }
        }
        row.addView(sw)
        if (!g.on) return row

        row.addView(stepper({ valueText(g) }, g.step, title = g.type.title, unit = g.unit,
            get = { g.value }, set = { g.value = it.coerceIn(g.type.min, g.maxValue); save() }))
        if (g.type == GoalType.CADENCE) {
            row.addView(text("at or above", 13f, Color.GRAY).apply { gravity = Gravity.CENTER })
            row.addView(stepper({ "${g.rpm} rpm" }, 5, title = "Cadence at or above", unit = "rpm",
                get = { g.rpm }, set = { g.rpm = it.coerceIn(GoalSet.RPM_MIN, GoalSet.RPM_MAX); save() }))
        }
        if (g.type == GoalType.TURN_AROUND) {
            row.addView(button(if (g.byTime) "By riding time (tap for km)" else "By distance (tap for time)") {
                g.byTime = !g.byTime
                g.value = if (g.byTime) 45 else 15
                save(); render()
            })
        }
        return row
    }

    /**
     * A value with large - and + buttons. Hold a button to keep changing (faster after a moment);
     * tap the number to type it in directly.
     */
    private fun stepper(label: () -> String, step: Int, title: String, unit: String,
                        get: () -> Int, set: (Int) -> Unit): LinearLayout {
        val value = text(label(), 26f, bold = true).apply { gravity = Gravity.CENTER }
        fun change(by: Int) { set(get() + by); value.text = label() }
        value.setOnClickListener { typeIn(title, unit, get()) { set(it); value.text = label() } }
        val big = (56 * dp).toInt()
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(repeatButton("\u2212") { n -> change(-step * n) }, LinearLayout.LayoutParams(big, big))
            addView(value, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(repeatButton("+") { n -> change(step * n) }, LinearLayout.LayoutParams(big, big))
        }
    }

    /** Fires once on touch, then repeats while held: every 120 ms after 400 ms, 5 steps at a time after 2 s. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun repeatButton(label: String, onStep: (Int) -> Unit) = Button(this).apply {
        text = label
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        var held = 0
        val repeat = object : Runnable {
            override fun run() {
                held++
                onStep(if (held > 14) 5 else 1)
                handler.postDelayed(this, 120)
            }
        }
        setOnTouchListener { v, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true; held = 0
                    onStep(1)
                    handler.postDelayed(repeat, 400)
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    handler.removeCallbacks(repeat)
                }
            }
            true
        }
    }

    /** Type a value: plain number, or h:mm for times. */
    private fun typeIn(title: String, unit: String, current: Int, apply: (Int) -> Unit) {
        val input = EditText(this).apply {
            inputType = if (unit == "min") InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME
                        else InputType.TYPE_CLASS_NUMBER
            setText(if (unit == "min" && current >= 60) GoalSet.hm(current) else current.toString())
            selectAll()
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (unit == "min") "$title (minutes, or h:mm)" else "$title ($unit)")
            .setView(input)
            .setPositiveButton("Set") { _, _ ->
                val t = input.text.toString().trim()
                val v = if (':' in t) {
                    val parts = t.split(':')
                    val h = parts[0].toIntOrNull(); val m = parts.getOrNull(1)?.toIntOrNull()
                    if (h != null && m != null) h * 60 + m else null
                } else t.toIntOrNull()
                if (v == null) toast("Enter a number${if (unit == "min") ", or h:mm" else ""}.") else apply(v)
            }
            .setNegativeButton("Cancel", null)
            .create()
        // Open the keypad straight away, no second tap needed.
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        input.requestFocus()
    }

    private fun valueText(g: Goal) = when {
        g.unit == "min" && g.value >= 60 -> "${GoalSet.hm(g.value)}  (${g.value} min)"
        else -> "${g.value} ${g.unit}"
    }

    private fun loadSet() {
        val saved = GoalStore.sets(this)
        // The plan's long ride is offered only when a long-ride goal is set (in Progress).
        val plan = GoalStore.planSet(this)
        val first = if (plan != null) 1 else 0
        val names = (if (plan != null) listOf("Plan: this week's long ride (${plan.shortText()})") else emptyList()) +
            saved.map { "${it.first}  (${it.second.shortText().ifEmpty { "no goals" }})" } +
            (if (saved.isNotEmpty()) listOf("Delete a saved set") else emptyList())
        if (names.isEmpty()) { toast("No saved goal sets yet. Save one first, or set a long-ride goal in Progress."); return }
        AlertDialog.Builder(this).setTitle("Load goals")
            .setItems(names.toTypedArray()) { _, i ->
                when {
                    plan != null && i == 0 -> { set = plan; save(); render() }
                    i - first < saved.size -> { set = saved[i - first].second.copy(); save(); render()
                        toast("Loaded ${saved[i - first].first}") }
                    else -> deleteSet(saved.map { it.first })
                }
            }.show()
    }

    private fun deleteSet(names: List<String>) {
        AlertDialog.Builder(this).setTitle("Delete which set?")
            .setItems(names.toTypedArray()) { _, i -> GoalStore.deleteSet(this, names[i]); toast("Deleted ${names[i]}") }
            .show()
    }

    private fun saveSet() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            hint = "Long Sunday"
        }
        AlertDialog.Builder(this).setTitle("Save these goals as")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) toast("Give the set a name.")
                else { GoalStore.saveSet(this, name, set.copy()); toast("Saved $name") }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
