package io.github.cloudlessride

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
    /** Resting heart rate from Health Connect: last read summary, and whether a read is under way. */
    private var rest: RestingHr.Summary? = null
    private var restRead = false

    override fun onResume() {
        super.onResume()
        // The permission may have been turned off in Android's settings meanwhile: the switch shows that.
        RestingHr.active(this)
        readRest()
    }

    /** Read again from Health Connect (when on and allowed), then redraw. */
    private fun readRest() {
        if (!RestingHr.active(this)) { rest = null; restRead = false; render(); return }
        render()
        RestingHr.read(this) { s ->
            if (isFinishing || isDestroyed) return@read
            rest = s; restRead = true; render()
        }
    }

    private fun birthYear(): Int? = getSharedPreferences("rider", 0).getInt("birthYear", 0).takeIf { it > 0 }
    private fun age(): Int? = birthYear()?.let { java.time.LocalDate.now().year - it }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Zones.load(this)
        body = Ui.screen(this, "Rider settings") { riderInfo() }
        render()
    }

    private fun text(s: String, size: Float, color: Int = Color.WHITE, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        fontFeatureSettings = "tnum"
        setPadding(0, (3 * dp).toInt(), 0, (3 * dp).toInt())
    }

    private fun render() {
        body.removeAllViews()   // also lets the suggestion holder be added again below
        if (RideState.recording) body.addView(text("A ride is running: changes apply from the next ride.", 14f, Zones.AMBER))

        // Heart rate zone
        section("HEART RATE ZONE (bpm)")
        rangeRow("Low", "heart rate low", { Zones.HR_LOW }, { Zones.HR_RANGE.first }, { Zones.HR_HIGH - 1 }) { Zones.saveHr(this, it, Zones.HR_HIGH); showSuggestion() }
        rangeRow("High", "heart rate high", { Zones.HR_HIGH }, { Zones.HR_LOW + 1 }, { Zones.HR_RANGE.last }) { Zones.saveHr(this, Zones.HR_LOW, it); showSuggestion() }
        body.addView(Button(this).apply {
            text = "Suggest from my age and resting heart rate"; isAllCaps = false
            setOnClickListener { suggest() }
        }, full())

        restingSection()

        // Cadence zone
        section("CADENCE ZONE (rpm)")
        rangeRow("Low", "cadence low", { Zones.CADENCE_LOW }, { Zones.CADENCE_RANGE.first }, { Zones.CADENCE_HIGH - 1 }) { Zones.saveCadence(this, it, Zones.CADENCE_HIGH) }
        rangeRow("High", "cadence high", { Zones.CADENCE_HIGH }, { Zones.CADENCE_LOW + 1 }, { Zones.CADENCE_RANGE.last }) { Zones.saveCadence(this, Zones.CADENCE_LOW, it) }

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
        body.addView(text("Past rides keep the zones they were ridden with until recounted.", 14f, Color.LTGRAY))
        body.addView(Button(this).apply {
            text = "Recount past rides with these zones"; isAllCaps = false
            setOnClickListener { confirmRecount() }
        }, full())
    }

    /** Resting heart rate from Health Connect (off until turned on), year of birth, and a zone suggestion from them. */
    private fun restingSection() {
        section("RESTING HEART RATE")
        val on = RestingHr.active(this)
        body.addView(android.widget.Switch(this).apply {
            text = "Use resting heart rate from Health Connect"; textSize = 16f; setTextColor(Color.WHITE)
            isChecked = on
            setOnCheckedChangeListener { _, checked ->
                if (!checked) { RestingHr.setSwitchedOn(this@RiderActivity, false); readRest() }
                else if (RestingHr.hasPermission(this@RiderActivity)) { RestingHr.setSwitchedOn(this@RiderActivity, true); readRest() }
                else requestPermissions(arrayOf(RestingHr.PERMISSION), REQ_REST)
            }
        }, full())
        if (!on) {
            body.addView(text("Off. When on, the app reads your resting heart rate from Health Connect, on this phone only, " +
                "to keep your heart rate zone current and to note a high reading before a ride. Nothing is sent anywhere.", 13f, Color.GRAY))
        } else {
            val r = rest
            val lines = when {
                !restRead -> "Reading from Health Connect\u2026"   // until the first answer arrives
                r == null -> "Couldn't read resting heart rate from Health Connect."
                r.days == 0 -> "No resting heart rate in Health Connect for the last 30 days."
                else -> listOf(
                    r.now?.let { "Now: $it bpm (middle value of the last 7 days)" }
                        ?: "Now: needs readings on ${RestingHr.RECENT_MIN_DAYS} of the last 7 days",
                    r.usual?.let { "Usual: $it bpm (middle value of 30 days, ${r.days} days with a reading)" }
                        ?: "Usual: needs readings on ${RestingHr.MIN_DAYS} days of the last 30 (so far ${r.days})"
                ).joinToString("\n")
            }
            body.addView(text(lines, 15f, Color.LTGRAY))
            body.addView(android.widget.Switch(this).apply {
                text = "Note before a ride when it's high"; textSize = 15f; setTextColor(Color.WHITE)
                isChecked = RestingHr.noteOn(this@RiderActivity)
                setOnCheckedChangeListener { _, checked -> RestingHr.setNoteOn(this@RiderActivity, checked) }
            }, full())
            body.addView(text("Shown on the start screen when this morning's reading is ${RestingHr.NOTE_ABOVE} or more above " +
                "your usual. A hint, not medical advice.", 13f, Color.GRAY))
        }

        // Year of birth: optional, for the zone suggestion (kept on this phone and in backups)
        val year = birthYear()
        body.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(text("Year of birth (optional)", 16f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(Button(context).apply {
                text = year?.toString() ?: "Set"; isAllCaps = false
                contentDescription = if (year == null) "Year of birth, not set, tap to set" else "Year of birth $year, tap to change"
                setOnClickListener { setBirthYear() }
            })
        }, full(top = 10))

        // A zone suggestion from the resting heart rate now, when it differs from the saved zone
        body.addView(suggestion, full(top = 10))
        showSuggestion()
    }

    /** Holds the zone suggestion, so changing the zone with − / + updates it without redrawing the screen. */
    private val suggestion by lazy { LinearLayout(this).apply { orientation = LinearLayout.VERTICAL } }

    private fun showSuggestion() {
        suggestion.removeAllViews()
        val now = rest?.now
        if (!RestingHr.active(this) || now == null) return
        val a = age()
        if (a == null) {
            suggestion.addView(text("Add your year of birth to get a heart rate zone suggestion from your resting heart rate.", 13f, Color.GRAY))
            return
        }
        val (low, high, _) = Zones.suggestHr(a, now) ?: return
        if (kotlin.math.abs(low - Zones.HR_LOW) < 3 && kotlin.math.abs(high - Zones.HR_HIGH) < 3) return
        suggestion.addView(Ui.card(this).apply {
            addView(text("From your resting heart rate now ($now bpm), the suggested zone is $low to $high bpm; " +
                "yours is ${Zones.HR_LOW} to ${Zones.HR_HIGH}.", 15f))
            addView(Button(context).apply {
                text = "Use $low to $high"; isAllCaps = false
                setOnClickListener { Zones.saveHr(this@RiderActivity, low, high); render() }
            }, full())
        }, full(0))
    }

    private fun setBirthYear() {
        val thisYear = java.time.LocalDate.now().year
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER; hint = "e.g. 1970"
            birthYear()?.let { setText(it.toString()); selectAll() }
        }
        val pad = (20 * dp).toInt()
        val box = LinearLayout(this).apply { setPadding(pad, pad / 2, pad, 0); addView(input, full(0)) }
        val prefs = getSharedPreferences("rider", 0)
        val dialog = AlertDialog.Builder(this).setTitle("Year of birth (${thisYear - 100} to ${thisYear - 10})").setView(box)
            .setPositiveButton("OK", null)
            .setNeutralButton("Clear") { _, _ -> prefs.edit().remove("birthYear").apply(); render() }
            .setNegativeButton("Cancel", null).create()
        dialog.setOnShowListener {
            // OK checks the year first; a wrong one keeps the dialog open to fix it
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val y = input.text.toString().toIntOrNull()
                if (y == null || y !in (thisYear - 100)..(thisYear - 10)) {
                    input.error = "A year from ${thisYear - 100} to ${thisYear - 10}"
                } else { prefs.edit().putInt("birthYear", y).apply(); dialog.dismiss(); render() }
            }
        }
        dialog.show()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (requestCode != REQ_REST) return
        if (RestingHr.hasPermission(this)) { RestingHr.setSwitchedOn(this, true); readRest() }
        else {
            RestingHr.setSwitchedOn(this, false); render()
            toast("Not allowed. To allow it: Settings > Security & privacy > Privacy controls > Health Connect > " +
                "App permissions > Cloudless Ride > Resting heart rate.")
        }
    }

    private fun riderInfo() =
        "Your own numbers. They colour the HR and CAD tiles (white in the zone, blue below, amber above), " +
        "the ride summary and Progress. Changes apply from the next ride.\n\n" +
        "Heart rate zone: an easy endurance zone. You can still speak in full sentences (the talk test). " +
        "The suggestion estimates your maximum as 208 - 0.7 x age (Tanaka) and takes 60 to 70% of the range " +
        "between resting and maximum (Karvonen). Real maximums vary a lot. A guide, not medical advice.\n\n" +
        "Cadence zone: pedal turns per minute. Many riders find 80 to 95 easy on the knees; if that feels too fast " +
        "for now, start lower and raise it.\n\n" +
        "Resting heart rate: off until you turn it on. Then the app reads the last 30 days from Health Connect " +
        "(written by Fit, Google Health or another app), on this phone only, and keeps nothing. \"Now\" is the middle " +
        "value of the last 7 days, \"usual\" of 30 days; they show only with enough readings, so a few odd days don't " +
        "count. When your zone from the resting heart rate now differs from yours by 3 or more, a suggestion appears; " +
        "nothing changes unless you accept it. The year of birth is only for that suggestion.\n\n" +
        "Past rides: Progress shows each ride's time in the zones as counted with the zones set at the time. " +
        "Recount to use the zones above. Opening a single ride always reads it from its file with your current zones."

    private fun section(s: String) = body.addView(text(s, 13f, Color.GRAY, bold = true).apply {
        setPadding(0, (18 * dp).toInt(), 0, (2 * dp).toInt())
    })

    private fun full(top: Int = 6) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        .apply { topMargin = (top * dp).toInt() }

    /** "Low   [-]  115  [+]": tap the number to type it. Limits keep low below high. */
    private fun rangeRow(label: String, what: String, get: () -> Int, min: () -> Int, max: () -> Int, set: (Int) -> Unit) {
        fun describe() = "$what ${get()}, tap to type"   // TalkBack reads this instead of the text, so it holds the number
        val value = text(get().toString(), 24f, bold = true).apply { gravity = Gravity.CENTER; contentDescription = describe() }
        fun change(to: Int) { set(to.coerceIn(min(), max())); value.text = get().toString(); value.contentDescription = describe() }
        value.setOnClickListener { typeIn(label, get(), min(), max()) { change(it) } }
        val big = (52 * dp).toInt()
        body.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(text(label, 16f), LinearLayout.LayoutParams((70 * dp).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(Button(context).apply { text = "\u2212"; contentDescription = "Decrease $what"; setOnClickListener { change(get() - 1) } }, LinearLayout.LayoutParams(big, big))
            addView(value, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(Button(context).apply { text = "+"; contentDescription = "Increase $what"; setOnClickListener { change(get() + 1) } }, LinearLayout.LayoutParams(big, big))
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
        val age = EditText(this).apply { hint = "Age (years)"; inputType = InputType.TYPE_CLASS_NUMBER; age()?.let { setText(it.toString()) } }
        val rest = EditText(this).apply {
            hint = "Resting heart rate (bpm)"; inputType = InputType.TYPE_CLASS_NUMBER
            this@RiderActivity.rest?.now?.let { setText(it.toString()) }   // from Health Connect, when on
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

    private companion object { const val REQ_REST = 7 }
}
