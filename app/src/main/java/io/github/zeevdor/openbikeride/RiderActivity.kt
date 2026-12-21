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
import android.widget.TextView
import android.widget.Toast

/**
 * Rider settings: the rider's own heart rate and cadence zones (app settings live elsewhere).
 * Changes apply from the next ride. Past rides keep the zones they were ridden with,
 * unless recounted here.
 */
class RiderActivity : Activity() {

    private val dp by lazy { resources.displayMetrics.density }
    private lateinit var body: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Zones.load(this)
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

    private fun text(s: String, size: Float, color: Int = Color.WHITE, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        fontFeatureSettings = "tnum"
        setPadding(0, (3 * dp).toInt(), 0, (3 * dp).toInt())
    }

    private fun render() {
        body.removeAllViews()
        body.addView(text("\u2190 Back", 17f, Color.LTGRAY).apply {
            setPadding(0, (6 * dp).toInt(), (24 * dp).toInt(), (10 * dp).toInt())
            setOnClickListener { finish() }
        })
        body.addView(text("RIDER SETTINGS", 20f, bold = true))
        body.addView(text("Your own numbers. They colour the HR and CAD tiles (white in the zone, blue below, amber above), " +
            "the ride summary and Progress. Changes apply from the next ride.", 14f, Color.LTGRAY))
        if (RideState.recording) body.addView(text("A ride is running: changes apply from the next ride.", 14f, Zones.AMBER))

        // Heart rate zone
        section("HEART RATE ZONE (bpm)")
        body.addView(text("An easy endurance zone: you can still speak in full sentences (the talk test). " +
            "A guide, not medical advice.", 14f, Color.LTGRAY))
        rangeRow("Low", { Zones.HR_LOW }, { Zones.HR_RANGE.first }, { Zones.HR_HIGH - 1 }) { Zones.saveHr(this, it, Zones.HR_HIGH) }
        rangeRow("High", { Zones.HR_HIGH }, { Zones.HR_LOW + 1 }, { Zones.HR_RANGE.last }) { Zones.saveHr(this, Zones.HR_LOW, it) }
        body.addView(Button(this).apply {
            text = "Suggest from my age and resting heart rate"; isAllCaps = false
            setOnClickListener { suggest() }
        }, full())

        // Cadence zone
        section("CADENCE ZONE (rpm)")
        body.addView(text("Pedal turns per minute. Many riders find 80 to 95 easy on the knees; " +
            "if that feels too fast for now, start lower and raise it.", 14f, Color.LTGRAY))
        rangeRow("Low", { Zones.CADENCE_LOW }, { Zones.CADENCE_RANGE.first }, { Zones.CADENCE_HIGH - 1 }) { Zones.saveCadence(this, it, Zones.CADENCE_HIGH) }
        rangeRow("High", { Zones.CADENCE_HIGH }, { Zones.CADENCE_LOW + 1 }, { Zones.CADENCE_RANGE.last }) { Zones.saveCadence(this, Zones.CADENCE_LOW, it) }

        body.addView(Button(this).apply {
            text = "Reset to defaults (HR ${Zones.DEF_HR_LOW} to ${Zones.DEF_HR_HIGH}, cadence ${Zones.DEF_CADENCE_LOW} to ${Zones.DEF_CADENCE_HIGH})"
            isAllCaps = false
            setOnClickListener {
                Zones.saveHr(this@RiderActivity, Zones.DEF_HR_LOW, Zones.DEF_HR_HIGH)
                Zones.saveCadence(this@RiderActivity, Zones.DEF_CADENCE_LOW, Zones.DEF_CADENCE_HIGH)
                render()
            }
        }, full(top = 18))

        // Past rides
        section("PAST RIDES")
        body.addView(text("Progress shows each ride's time in the zones as counted with the zones set at the time. " +
            "You can recount all of them with the zones above. (Opening a single ride from Progress always " +
            "reads it from its file with your current zones.)", 14f, Color.LTGRAY))
        body.addView(Button(this).apply {
            text = "Recount past rides with these zones"; isAllCaps = false
            setOnClickListener { confirmRecount() }
        }, full())
    }

    private fun section(s: String) = body.addView(text(s, 13f, Color.GRAY, bold = true).apply {
        setPadding(0, (18 * dp).toInt(), 0, (2 * dp).toInt())
    })

    private fun full(top: Int = 6) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        .apply { topMargin = (top * dp).toInt() }

    /** "Low   [-]  115  [+]": tap the number to type it. Limits keep low below high. */
    private fun rangeRow(label: String, get: () -> Int, min: () -> Int, max: () -> Int, set: (Int) -> Unit) {
        val value = text(get().toString(), 24f, bold = true).apply { gravity = Gravity.CENTER }
        fun change(to: Int) { set(to.coerceIn(min(), max())); value.text = get().toString() }
        value.setOnClickListener { typeIn(label, get(), min(), max()) { change(it) } }
        val big = (52 * dp).toInt()
        body.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(text(label, 16f), LinearLayout.LayoutParams((70 * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(Button(context).apply { text = "\u2212"; setOnClickListener { change(get() - 1) } }, LinearLayout.LayoutParams(big, big))
            addView(value, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(Button(context).apply { text = "+"; setOnClickListener { change(get() + 1) } }, LinearLayout.LayoutParams(big, big))
        })
    }

    private fun typeIn(title: String, current: Int, min: Int, max: Int, apply: (Int) -> Unit) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER; setText(current.toString()); selectAll()
        }
        val pad = (20 * dp).toInt()
        val box = LinearLayout(this).apply { setPadding(pad, pad / 2, pad, 0); addView(input, full(0)) }
        AlertDialog.Builder(this).setTitle("$title ($min to $max)").setView(box)
            .setPositiveButton("OK") { _, _ -> input.text.toString().toIntOrNull()?.let(apply) }
            .setNegativeButton("Cancel", null).show()
    }

    /** Suggest a heart rate zone from age and resting heart rate; nothing is stored but the zone you accept. */
    private fun suggest() {
        val pad = (20 * dp).toInt()
        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
        val age = EditText(this).apply { hint = "Age (years)"; inputType = InputType.TYPE_CLASS_NUMBER }
        val rest = EditText(this).apply {
            hint = "Resting heart rate (bpm)"; inputType = InputType.TYPE_CLASS_NUMBER
        }
        form.addView(text("Resting heart rate: measured lying down after waking, or as shown by your watch or Google Health.", 13f, Color.GRAY))
        form.addView(age); form.addView(rest)
        val dialog = AlertDialog.Builder(this).setTitle("Suggest a heart rate zone").setView(ScrollView(this).apply { addView(form) })
            .setPositiveButton("Suggest", null).setNegativeButton("Cancel", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val s = Zones.suggestHr(age.text.toString().toIntOrNull() ?: -1, rest.text.toString().toIntOrNull() ?: -1)
                if (s == null) { toast("Enter an age of 10 to 100 and a resting heart rate of 30 to 110."); return@setOnClickListener }
                dialog.dismiss()
                val (low, high, max) = s
                AlertDialog.Builder(this)
                    .setTitle("Suggested: $low to $high bpm")
                    .setMessage("Estimated maximum heart rate: about $max bpm (208 - 0.7 x age). The zone is 60 to 70% " +
                        "of the range between resting and maximum.\n\nReal maximums vary a lot between people, so check it " +
                        "on a ride with the talk test: you should still be able to speak in full sentences.")
                    .setPositiveButton("Use $low to $high") { _, _ -> Zones.saveHr(this, low, high); render() }
                    .setNegativeButton("Keep mine", null)
                    .show()
            }
        }
        dialog.show()
    }

    /** Warning step first: this changes the zone figures of every past ride in Progress. */
    private fun confirmRecount() {
        val n = try { HistoryStore.load(this).size } catch (_: Exception) { 0 }
        if (n == 0) { toast("No past rides yet."); return }
        AlertDialog.Builder(this)
            .setTitle("Recount $n past rides?")
            .setMessage("The time in heart rate and cadence zones of all $n rides in Progress will be counted again with " +
                "HR ${Zones.HR_LOW} to ${Zones.HR_HIGH} and cadence ${Zones.CADENCE_LOW} to ${Zones.CADENCE_HIGH}.\n\n" +
                "The earlier figures are replaced; to go back, set the old zones and recount again. " +
                "Your ride files are not changed. Rides whose file was deleted keep their figures.")
            .setPositiveButton("Recount") { _, _ -> recount() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun recount() {
        val wait = AlertDialog.Builder(this).setMessage("Recounting\u2026").setCancelable(false).show()
        Thread {
            val r = try { HistoryStore.recountZones(this) } catch (_: Exception) { null }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                wait.dismiss()
                val msg = if (r == null) "Recount failed; nothing was changed." else
                    "Recounted ${r.first} rides." + if (r.second > 0) " ${r.second} kept their figures (ride file not found)." else ""
                AlertDialog.Builder(this).setMessage(msg).setPositiveButton("OK", null).show()
            }
        }.start()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
