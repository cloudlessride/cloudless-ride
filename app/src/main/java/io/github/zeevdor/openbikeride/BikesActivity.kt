package io.github.zeevdor.openbikeride

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Bike profiles: name, type and wheel size. Tap a bike to ride it next, "Edit" to change it.
 * The wheel size only matters with a speed sensor; without one, GPS gives speed and distance.
 */
class BikesActivity : Activity() {

    private val dp by lazy { resources.displayMetrics.density }
    private lateinit var body: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
        body.addView(text("BIKES", 20f, bold = true))
        body.addView(text("Tap a bike to ride it next. Each ride records its bike.", 14f, Color.LTGRAY))
        if (RideState.recording) body.addView(text("A ride is running: changes apply from the next ride.", 14f, Zones.AMBER))

        val active = BikeStore.active(this)
        for (b in BikeStore.all(this)) {
            val isActive = b.id == active.id
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, (12 * dp).toInt(), 0, (4 * dp).toInt())
                isClickable = true
                setOnClickListener { BikeStore.setActive(this@BikesActivity, b.id); render() }
            }
            item.addView(text((if (isActive) "\u2713 " else "") + b.name, 18f,
                if (isActive) Color.rgb(143, 214, 148) else Color.WHITE, bold = true))
            val tyre = Tyres.labelFor(b.circumferenceMm)?.let { "$it, " } ?: ""
            item.addView(text("${b.type} \u00B7 ${b.wheelLabel} wheel (speed sensor): $tyre${b.circumferenceMm} mm", 15f, Color.LTGRAY))
            body.addView(item)
            body.addView(LinearLayout(this).apply {
                addView(Button(context).apply { text = "Edit"; setOnClickListener { edit(b) } })
                if (BikeStore.all(context).size > 1) addView(Button(context).apply {
                    text = "Delete"; setOnClickListener { confirmDelete(b) }
                })
            })
        }
        body.addView(Button(this).apply {
            text = "Add a bike"
            setOnClickListener {
                edit(Bike(BikeStore.newId(this@BikesActivity), "", "Road", 2105), isNew = true)
            }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = (16 * dp).toInt()
        })
        body.addView(text("\nWheel size is for the wheel with the speed sensor, front or rear: only that wheel is measured. " +
            "Pick its tyre, or measure one roll of that wheel in mm. Without a speed sensor it isn't used (GPS gives speed). " +
            "With one, the ride summary checks the size against GPS and offers a correction.", 13f, Color.GRAY))
    }

    private fun confirmDelete(b: Bike) {
        AlertDialog.Builder(this)
            .setTitle("Delete ${b.name}?")
            .setMessage("Rides already recorded keep its name.")
            .setPositiveButton("Delete") { _, _ -> BikeStore.delete(this, b.id); render() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Edit or add a bike in a dialog: name, type, wheel circumference (with a tyre picker). */
    private fun edit(b: Bike, isNew: Boolean = false) {
        var type = b.type
        var wheelPos = b.sensorWheel
        val pad = (16 * dp).toInt()
        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
        val name = EditText(this).apply {
            hint = "Name, e.g. Road bike"; setText(b.name); setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        val typeBtn = Button(this).apply { text = "Type: $type" }
        typeBtn.setOnClickListener {
            AlertDialog.Builder(this).setTitle("Type")
                .setItems(Bike.TYPES.toTypedArray()) { _, i -> type = Bike.TYPES[i]; typeBtn.text = "Type: $type" }
                .show()
        }
        fun wheelText() = "Speed sensor on: ${if (wheelPos == Bike.REAR) "rear" else "front"} wheel"
        val wheelBtn = Button(this).apply { text = wheelText() }
        wheelBtn.setOnClickListener {
            AlertDialog.Builder(this).setTitle("Speed sensor is on the")
                .setItems(arrayOf("Front wheel hub", "Rear wheel hub")) { _, i ->
                    wheelPos = if (i == 0) Bike.FRONT else Bike.REAR; wheelBtn.text = wheelText()
                }
                .show()
        }
        val mm = EditText(this).apply {
            hint = "Wheel circumference, mm"; setText(b.circumferenceMm.toString())
            inputType = InputType.TYPE_CLASS_NUMBER; setSingleLine()
        }
        val tyreBtn = Button(this).apply { text = "Pick that wheel's tyre size" }
        tyreBtn.setOnClickListener {
            AlertDialog.Builder(this).setTitle("Tyre size")
                .setItems(Tyres.SIZES.map { "${it.first}   ${it.second} mm" }.toTypedArray()) { _, i ->
                    mm.setText(Tyres.SIZES[i].second.toString())
                }
                .show()
        }
        form.addView(name); form.addView(typeBtn)
        form.addView(text("Wheel size: the wheel with the speed sensor", 13f, Color.GRAY).apply { setPadding(0, (10 * dp).toInt(), 0, 0) })
        form.addView(wheelBtn)
        form.addView(text("Its circumference (mm)", 13f, Color.GRAY))
        form.addView(mm); form.addView(tyreBtn)

        val dialog = AlertDialog.Builder(this)
            .setTitle(if (isNew) "Add a bike" else "Edit ${b.name}")
            .setView(ScrollView(this).apply { addView(form) })   // stays usable with the keyboard open
            .setPositiveButton("Save", null)
            .setNegativeButton("Cancel", null)
            .create()
        dialog.setOnShowListener {
            // Validate before closing, so a typo doesn't lose the form.
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val n = Bike.csvSafe(name.text.toString()).take(30)
                val c = mm.text.toString().toIntOrNull()
                when {
                    n.isEmpty() -> toast("Give the bike a name.")
                    BikeStore.all(this).any { it.id != b.id && it.name.equals(n, ignoreCase = true) } ->
                        toast("There is already a bike called $n.")
                    c == null || c < Bike.MIN_MM || c > Bike.MAX_MM ->
                        toast("Wheel circumference should be ${Bike.MIN_MM} to ${Bike.MAX_MM} mm.")
                    else -> {
                        BikeStore.put(this, Bike(b.id, n, type, c, wheelPos))
                        if (isNew) BikeStore.setActive(this, b.id)
                        dialog.dismiss(); render()
                    }
                }
            }
        }
        dialog.show()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
