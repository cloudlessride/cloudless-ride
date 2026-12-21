package io.github.zeevdor.openbikeride

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** One past ride from Progress, shown with the same visual summary as after Stop. */
class RideDetailActivity : Activity() {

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
        body.addView(back())
        body.addView(TextView(this).apply { text = "Reading ride..."; setTextColor(Color.LTGRAY); textSize = 15f })

        val name = intent.getStringExtra(EXTRA_NAME) ?: return finish()
        Thread {
            val read = try { RideReader.read(this, name) } catch (_: Exception) { null }
            val history = try { HistoryStore.load(this) } catch (_: Exception) { emptyList() }
            runOnUiThread { if (!isFinishing && !isDestroyed) show(name, read, history) }
        }.start()
    }

    private fun back() = TextView(this).apply {
        text = "← Back"; textSize = 17f; setTextColor(Color.LTGRAY)
        setPadding(0, (6 * dp).toInt(), (24 * dp).toInt(), (10 * dp).toInt())
        setOnClickListener { finish() }
    }

    private fun show(name: String, read: Pair<RideStats, RideSeries>?, history: List<RideStats>) {
        body.removeAllViews()
        body.addView(back())
        val saved = history.firstOrNull { it.name == name }
        if (read == null && saved == null) {
            body.addView(TextView(this).apply {
                text = "This ride's file can't be read. It may have been deleted, or the app was reinstalled since."
                setTextColor(Color.LTGRAY); textSize = 15f
            })
            return
        }
        val stats = read?.first ?: saved!!
        // Goal details aren't in the ride file; the history keeps how many were met.
        val goals = saved?.takeIf { it.goalsTotal > 0 }?.let {
            listOf((it.goalsMet == it.goalsTotal) to "Goals met ${it.goalsMet} of ${it.goalsTotal}")
        } ?: emptyList()
        val previous = history.filter { it.startMs < stats.startMs }.maxByOrNull { it.startMs }
        body.addView(SummaryBuilder.build(this, stats, read?.second, goals, null, previous,
            Plan.summaryLine(this, history, System.currentTimeMillis()), null))
    }

    companion object { const val EXTRA_NAME = "name" }
}
