package io.github.cloudlessride

import android.content.Context
import android.content.pm.PackageManager
import android.health.connect.HealthConnectException
import android.health.connect.HealthConnectManager
import android.health.connect.ReadRecordsRequestUsingFilters
import android.health.connect.ReadRecordsResponse
import android.health.connect.TimeInstantRangeFilter
import android.health.connect.datatypes.RestingHeartRateRecord
import android.os.Handler
import android.os.Looper
import android.os.OutcomeReceiver
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Resting heart rate from Health Connect, whichever app wrote it (for example Fit or Google Health).
 * Only when the rider turns it on in Rider settings and allows it: off until then.
 *
 * Read when needed, worked out on the spot, never stored. Android lets an app read the last 30 days
 * by default, which is all this uses. It keeps the rider's heart rate zone current and gives a gentle
 * note before a ride when this morning's reading is clearly above the usual.
 *
 * Guardrails, so sparse or old data says nothing:
 *  - "usual" needs readings on at least [MIN_DAYS] days of the last 30 (today not counted);
 *  - "now" needs readings on at least [RECENT_MIN_DAYS] of the last 7 days;
 *  - the pre-ride note needs both a usual and a reading from today.
 */
object RestingHr {
    const val PERMISSION = "android.permission.health.READ_RESTING_HEART_RATE"
    const val MIN_DAYS = 7
    const val RECENT_MIN_DAYS = 3
    const val NOTE_ABOVE = 5          // bpm above usual before the note shows
    private const val PREFS = "rider"
    private const val KEY_ON = "restFromHc"
    private const val KEY_NOTE = "restNote"
    private val background = Executors.newSingleThreadExecutor()

    fun hasPermission(ctx: Context) = ctx.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED
    fun switchedOn(ctx: Context) = ctx.getSharedPreferences(PREFS, 0).getBoolean(KEY_ON, false)
    fun setSwitchedOn(ctx: Context, on: Boolean) = ctx.getSharedPreferences(PREFS, 0).edit().putBoolean(KEY_ON, on).apply()
    fun noteOn(ctx: Context) = ctx.getSharedPreferences(PREFS, 0).getBoolean(KEY_NOTE, true)
    fun setNoteOn(ctx: Context, on: Boolean) = ctx.getSharedPreferences(PREFS, 0).edit().putBoolean(KEY_NOTE, on).apply()

    /** On and allowed. If the permission was taken away in Android's settings (or a backup turned the
     *  switch on for a phone that never allowed it), the switch goes off too, so it never claims more than it has. */
    fun active(ctx: Context): Boolean {
        if (!switchedOn(ctx)) return false
        if (!hasPermission(ctx)) { setSwitchedOn(ctx, false); return false }
        return true
    }

    /** What the last 30 days say. [days]: days with a reading. Values in bpm, or null when the guardrails say "not enough". */
    data class Summary(val days: Int, val now: Int?, val usual: Int?, val today: Int?) {
        /** How far this morning's reading is above the usual, when both exist. */
        val aboveUsual: Int? get() = if (usual != null && today != null) today - usual else null
        val note: String? get() = aboveUsual?.takeIf { it >= NOTE_ABOVE }?.let {
            "Resting heart rate is $it above your usual today: an easy ride may feel better."
        }
    }

    /** The guardrails and medians, apart from Health Connect so they can be checked on their own.
     *  [readings]: (local date, bpm); several a day become that day's middle value. */
    fun summarize(readings: List<Pair<LocalDate, Int>>, today: LocalDate): Summary {
        val from = today.minusDays(29)
        val daily = readings.filter { (d, bpm) -> !d.isBefore(from) && !d.isAfter(today) && bpm in 25..150 }
            .groupBy({ it.first }, { it.second }).mapValues { (_, v) -> median(v) }
        val past = daily.filterKeys { it != today }
        val usual = if (past.size >= MIN_DAYS) median(past.values) else null
        val week = daily.filterKeys { it.isAfter(today.minusDays(7)) }
        val now = if (week.size >= RECENT_MIN_DAYS) median(week.values) else null
        return Summary(daily.size, now, usual, daily[today])
    }

    private fun median(v: Collection<Int>): Int {
        val s = v.sorted(); val m = s.size / 2
        return if (s.size % 2 == 1) s[m] else ((s[m - 1] + s[m]) / 2.0).roundToInt()
    }

    /** Reads the last 30 days and answers on the main thread: null when off, not allowed, unavailable or failed. */
    fun read(ctx: Context, done: (Summary?) -> Unit) {
        val main = Handler(Looper.getMainLooper())
        val answer = { s: Summary? -> main.post { done(s) }; Unit }
        if (!active(ctx)) return answer(null)
        val hc = ctx.getSystemService(HealthConnectManager::class.java) ?: return answer(null)
        val zone = ZoneId.systemDefault()
        val now = Instant.now()
        try {
            val request = ReadRecordsRequestUsingFilters.Builder(RestingHeartRateRecord::class.java)
                .setTimeRangeFilter(TimeInstantRangeFilter.Builder()
                    .setStartTime(now.minus(30, ChronoUnit.DAYS)).setEndTime(now).build())
                .setPageSize(1000)
                .build()
            hc.readRecords(request, background,
                object : OutcomeReceiver<ReadRecordsResponse<RestingHeartRateRecord>, HealthConnectException> {
                    override fun onResult(r: ReadRecordsResponse<RestingHeartRateRecord>) {
                        val readings = r.records.map { rec ->
                            val z = rec.zoneOffset ?: zone.rules.getOffset(rec.time)
                            rec.time.atOffset(z).toLocalDate() to rec.beatsPerMinute.toInt()
                        }
                        answer(summarize(readings, LocalDate.now(zone)))
                    }
                    override fun onError(e: HealthConnectException) { answer(null) }
                })
        } catch (_: Exception) {
            answer(null)   // never let Health Connect trouble reach the rider
        }
    }
}
