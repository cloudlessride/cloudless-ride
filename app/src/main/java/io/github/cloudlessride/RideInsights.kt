package io.github.cloudlessride

import android.content.Context
import org.json.JSONObject
import java.time.Instant
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Ride insights (test): after a ride, one calm, neutral line about it, worked out on this phone from your
 * earlier rides with simple statistics. Nothing leaves the phone; nothing is added to ride files or backups.
 *
 * Three layers:
 *  1. Gatekeeper: which rides are good enough to learn from (per bike, by the name in the ride file).
 *  2. Baseline: weighted ridge regression of warm heart rate on moving speed and climb rate over a bike's last
 *     rides (newer ones count more), checked by leaving each ride out in turn.
 *  3. Interpreter: shows a difference from that baseline only when the model is trustworthy, the ride is
 *     within what it has seen, and the difference is both practical and clear; otherwise a single-ride note
 *     (cardiac drift, climbing cadence, time in zone) or how far learning has got.
 *
 * Each ride's numbers are kept in the ride index (RideIndex), worked out once per file.
 * Also, for the diagnostics only: how much heart rate trails speed and cadence on each ride (never shown on
 * the ride screen, never used for the headline). All maths is metric; text goes through [Units].
 * The pure parts (fitting, lags, interpreting) use no Android, so they can be checked off the phone.
 */
object RideInsights {

    // ---- Tuning (easy to change after field tests) -----------------------------------------------------
    const val MODEL_VERSION = 3                // 2: lags up to 90 s; 3: one altitude scale (no jump when GPS sets the level)
    const val MIN_MOVING_S = 15 * 60L          // 15 min moving
    const val MIN_HR_COVERAGE = 0.70           // >= 70% of moving seconds have heart rate
    const val MIN_HR_SAMPLES = 600L
    const val MIN_DISTANCE_M = 3000.0
    const val MIN_AVG_SPEED_KMH = 5.0
    const val MAX_AVG_SPEED_KMH = 50.0
    const val WARMUP_SKIP_S = 120              // skip the first 2 min for the ride's heart rate average
    const val DRIFT_MIN_MOVING_S = 30 * 60L    // >= 30 min ride for cardiac drift
    const val DRIFT_WARMUP_SKIP_S = 300        // skip the first 5 min for drift
    const val MIN_MODEL_RIDES = 8              // cold-start cutoff per bike
    const val MAX_MODEL_RIDES = 30             // most recent qualifying rides per bike
    const val RECENCY_HALF_LIFE_DAYS = 60.0
    const val RIDGE_LAMBDA = 1.0               // penalty in standardized space
    const val MIN_SPEED_STD_KMH = 0.5          // below this: no regression
    const val MIN_CLIMB_STD_MPKM = 2.0         // below this: speed-only model
    const val MAX_LOO_MAE_BPM = 7.0            // suppress the baseline if noisier than this
    const val MIN_DELTA_BPM = 5.0              // practical threshold
    const val MIN_DELTA_SIGMA = 1.5            // statistical threshold (x leave-one-out RMSE)
    const val EXTRAPOLATION_MARGIN = 0.20      // 20% beyond the training range
    const val STEEP_GRADE_PCT = 4.0            // climbing-cadence check
    const val MIN_CLIMB_CAD_SAMPLES = 60       // >= 60 s on grades >= 4%
    const val DRIFT_NOTE_PCT = 5.0
    const val CLIMB_STEP_M = 2.0               // climb counted in steps of 2 m of smoothed elevation (damps GPS noise)
    val TAU_CANDIDATES_S = intArrayOf(0, 15, 30, 45, 60, 90)   // wrist heart rate can trail by a minute or more

    enum class Kind { BASELINE_DELTA, CARDIAC_DRIFT, CLIMB_CADENCE, ZONE_SUMMARY, LEARNING }

    /** The rider's zones, passed in so the interpreter needs nothing from Android. */
    data class ZoneSet(val hrLow: Int, val hrHigh: Int, val cadLow: Int, val cadHigh: Int) {
        val signature get() = "$hrLow-$hrHigh-$cadLow-$cadHigh"
    }

    data class RideFeatures(
        val name: String, val startMs: Long, val bike: String, val imported: Boolean,
        val movingS: Long, val distanceM: Double, val climbM: Double,
        val avgSpeedKmh: Double, val climbRateMPKm: Double,
        val meanHrWarm: Double, val hrCount: Long, val hrCoverage: Double,
        val cadCount: Long, val meanCad: Double?,
        val climbCadMean: Double?, val climbCadSamples: Int,
        val driftPct: Double?, val driftValid: Boolean,
        val hrZones: Triple<Long, Long, Long>,
        val bestTauS: Int?, val hrSpeedLagS: Int?, val hrSpeedLagR: Double?,
        val hrCadLagS: Int?, val hrCadLagR: Double?,
    )

    data class BaselineModel(
        val bike: String, val qualifyingCount: Int, val importedCount: Int, val usedClimbFeature: Boolean,
        val w0: Double, val w1Speed: Double, val w2Climb: Double,
        val speedMin: Double, val speedMax: Double, val climbMin: Double, val climbMax: Double,
        val looMaeBpm: Double, val looRmseBpm: Double, val constRmseBpm: Double,
        val effMedian: Double, val effMad: Double, val climbCadMedian: Double?, val climbCadMad: Double?,
        val medianBestTauS: Int?,
    ) {
        fun predict(speedKmh: Double, climbMPKm: Double) = w0 + w1Speed * speedKmh + w2Climb * climbMPKm
    }

    data class Report(
        val rideName: String, val bike: String, val headline: String?, val detail: String?, val kind: Kind,
        val primarySuppressedReason: String?, val expectedHr: Double?, val actualHr: Double?, val deltaBpm: Double?,
        val model: BaselineModel?, val features: RideFeatures, val trainingCount: Int, val trainingImported: Int,
        val trainingNoBike: Int = 0,
        /** How the rider said the ride felt (RideFeel), read when the diagnostics are opened; not used by the model. */
        val feelLine: (() -> String?)? = null,
    ) {
        /** Written when asked for (the card's info button), so it is always in the units chosen now. */
        val diagnosticsText: String
            get() = diagnostics(features, model, primarySuppressedReason, expectedHr, actualHr, trainingCount, trainingImported,
                trainingNoBike, feelLine?.invoke())
    }

    // ---- Reading a ride file (never changed) --------------------------------------------------------------

    /** A ride's seconds as arrays. NaN = no reading. [seg]: moving segment id, -1 when stopped. */
    class Series(
        val elapsed: IntArray, val hr: FloatArray, val cad: FloatArray, val speed: FloatArray,
        val dist: FloatArray, val elev: FloatArray, val grade: FloatArray,
        val startMs: Long, val bike: String, val imported: Boolean,
    ) {
        val n get() = elapsed.size
        val moving = BooleanArray(n) { (speed[it] >= 1.5f) || (cad[it] > 0f) }
        val seg = IntArray(n).also { s ->
            var id = -1
            for (i in 0 until n) {
                if (!moving[i]) { s[i] = -1; continue }
                val newSeg = i == 0 || !moving[i - 1] || elapsed[i] - elapsed[i - 1] > 10
                if (newSeg) id++
                s[i] = id
            }
        }
    }

    /** Parses the ride CSV (13 columns, as written while riding or by the TCX import); bad rows are skipped. */
    fun parse(lines: Sequence<String>): Series? {
        var cols: Map<String, Int>? = null
        val el = ArrayList<Int>(); val hr = ArrayList<Float>(); val cad = ArrayList<Float>(); val sp = ArrayList<Float>()
        val di = ArrayList<Float>(); val ev = ArrayList<Float>(); val evRaw = ArrayList<Float>(); val gr = ArrayList<Float>()
        var start = 0L; var bike = ""; var fileRows = 0; var rows = 0
        for (line in lines) {
            val cm = cols
            if (cm == null) {
                if (!line.startsWith("time,elapsed_s")) return null
                cols = line.split(',').withIndex().associate { it.value.trim() to it.index }
                continue
            }
            val f = line.split(',')
            fun col(name: String): String? = cm[name]?.let { f.getOrNull(it) }?.trim()?.takeIf { it.isNotEmpty() }
            fun num(name: String) = col(name)?.toFloatOrNull()?.takeIf { it.isFinite() } ?: Float.NaN
            val e = col("elapsed_s")?.toIntOrNull() ?: continue
            if (el.isNotEmpty() && e <= el.last()) continue
            if (start == 0L) start = col("time")?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L
            if (bike.isEmpty()) bike = col("bike").orEmpty()
            if (col("speed_source") == "file") fileRows++
            rows++
            el.add(e)
            hr.add(num("heart_rate").let { if (it in 30f..230f) it else Float.NaN })
            cad.add(num("cadence_rpm").let { if (it in 0f..250f) it else Float.NaN })
            sp.add(num("speed_kmh").let { if (it in 0f..120f) it else Float.NaN })
            di.add(num("distance_m"))
            ev.add(num("elevation_m")); evRaw.add(num("altitude_m"))
            gr.add(num("grade_pct").let { if (it in -40f..40f) it else Float.NaN })
            if (rows > 48 * 3600) break
        }
        if (cols == null || el.isEmpty()) return null
        return Series(el.toIntArray(), hr.toFloatArray(), cad.toFloatArray(), sp.toFloatArray(), di.toFloatArray(),
            ElevationJoin.join(ev.toFloatArray(), evRaw.toFloatArray()).elev, gr.toFloatArray(), start, bike, imported = fileRows * 2 > rows)
    }

    // ---- Signal helpers (pure) ----------------------------------------------------------------------------

    /** Centered (zero-phase) mean over +/- [halfWindow] seconds, never across a pause. */
    fun centeredMean(arr: FloatArray, seg: IntArray, halfWindow: Int): FloatArray {
        val out = FloatArray(arr.size) { Float.NaN }
        for (i in arr.indices) {
            if (seg[i] < 0) continue
            var sum = 0.0; var c = 0
            for (j in max(0, i - halfWindow)..min(arr.size - 1, i + halfWindow)) {
                if (seg[j] == seg[i] && !arr[j].isNaN()) { sum += arr[j]; c++ }
            }
            if (c > 0) out[i] = (sum / c).toFloat()
        }
        return out
    }

    /** First-order lag with time constant [tauS] seconds (0 = unfiltered); restarts at each new segment. */
    fun exponentialLag(x: FloatArray, seg: IntArray, tauS: Int): FloatArray {
        if (tauS <= 0) return x.copyOf()
        val out = FloatArray(x.size) { Float.NaN }
        var eff = Float.NaN
        for (i in x.indices) {
            if (seg[i] < 0) { eff = Float.NaN; continue }
            val restart = i == 0 || seg[i - 1] != seg[i] || eff.isNaN()
            if (x[i].isNaN()) { out[i] = eff; continue }
            eff = if (restart) x[i] else eff + (x[i] - eff) / tauS
            out[i] = eff
        }
        return out
    }

    private fun pearson(a: DoubleArray, b: DoubleArray, n: Int): Double? {
        if (n < 3) return null
        var ma = 0.0; var mb = 0.0
        for (i in 0 until n) { ma += a[i]; mb += b[i] }
        ma /= n; mb /= n
        var sab = 0.0; var saa = 0.0; var sbb = 0.0
        for (i in 0 until n) { val da = a[i] - ma; val db = b[i] - mb; sab += da * db; saa += da * da; sbb += db * db }
        if (saa < 1e-9 || sbb < 1e-9) return null
        return sab / sqrt(saa * sbb)
    }

    /**
     * How many seconds [y] (heart rate) trails [x], by cross-correlating their first differences over shifts
     * of -10..+90 s. Returns (lag, r) only when the peak is clear (r >= 0.25 and 0.05 above any peak 10 s or
     * more away); null means inconclusive.
     */
    fun estimateLagSeconds(x: FloatArray, y: FloatArray, seg: IntArray, minLag: Int = -10, maxLag: Int = 90): Pair<Int, Double>? {
        val n = x.size
        fun diff(a: FloatArray) = FloatArray(n) { i ->
            if (i == 0 || seg[i] < 0 || seg[i] != seg[i - 1] || a[i].isNaN() || a[i - 1].isNaN()) Float.NaN else a[i] - a[i - 1]
        }
        val dx = diff(x); val dy = diff(y)
        val bufA = DoubleArray(n); val bufB = DoubleArray(n)
        val rs = HashMap<Int, Double>()
        for (lag in minLag..maxLag) {
            var c = 0
            for (i in 0 until n) {
                val j = i + lag
                if (j < 0 || j >= n || dx[i].isNaN() || dy[j].isNaN() || seg[i] != seg[j]) continue
                bufA[c] = dx[i].toDouble(); bufB[c] = dy[j].toDouble(); c++
            }
            if (c >= 300) pearson(bufA, bufB, c)?.let { rs[lag] = it }
        }
        val best = rs.maxByOrNull { it.value } ?: return null
        if (best.value < 0.25) return null
        val rival = rs.filter { abs(it.key - best.key) >= 10 }.maxOfOrNull { it.value } ?: Double.NEGATIVE_INFINITY
        if (best.value - rival < 0.05) return null
        return best.key to best.value
    }

    /** The heart-rate lag (tau) that best explains this ride's heart rate from speed and climbing, or null. */
    fun bestTau(speedSm: FloatArray, gradeSm: FloatArray, hr: FloatArray, seg: IntArray, elapsed: IntArray): Int? {
        val grade = FloatArray(gradeSm.size) { if (gradeSm[it].isNaN()) Float.NaN else gradeSm[it].coerceIn(0f, 15f) }
        var bestTau: Int? = null; var bestRmse = Double.POSITIVE_INFINITY
        for (tau in TAU_CANDIDATES_S) {
            val xs = exponentialLag(speedSm, seg, tau); val gs = exponentialLag(grade, seg, tau)
            val idx = (hr.indices).filter { seg[it] >= 0 && elapsed[it] >= WARMUP_SKIP_S && !hr[it].isNaN() && !xs[it].isNaN() }
            if (idx.size < 900) return null
            val x1 = DoubleArray(idx.size) { xs[idx[it]].toDouble() }
            val x2 = DoubleArray(idx.size) { gs[idx[it]].let { g -> if (g.isNaN()) 0.0 else g.toDouble() } }
            val y = DoubleArray(idx.size) { hr[idx[it]].toDouble() }
            val rmse = olsRmse(x1, x2, y) ?: return null
            if (rmse < bestRmse - 1e-9) { bestRmse = rmse; bestTau = tau }
        }
        return bestTau
    }

    /** Residual RMSE of y ~ a + b x1 (+ c x2 when x2 varies); null when x1 doesn't vary. */
    private fun olsRmse(x1: DoubleArray, x2: DoubleArray, y: DoubleArray): Double? {
        val n = y.size
        val m1 = x1.average(); val m2 = x2.average(); val my = y.average()
        var s11 = 0.0; var s22 = 0.0; var s12 = 0.0; var s1y = 0.0; var s2y = 0.0
        for (i in 0 until n) {
            val a = x1[i] - m1; val b = x2[i] - m2; val c = y[i] - my
            s11 += a * a; s22 += b * b; s12 += a * b; s1y += a * c; s2y += b * c
        }
        if (s11 / n < 0.25) return null
        val (b1, b2) = if (s22 / n < 1e-6) (s1y / s11) to 0.0 else {
            val det = s11 * s22 - s12 * s12
            if (abs(det) < 1e-9) (s1y / s11) to 0.0 else ((s22 * s1y - s12 * s2y) / det) to ((s11 * s2y - s12 * s1y) / det)
        }
        var se = 0.0
        for (i in 0 until n) { val r = y[i] - (my + b1 * (x1[i] - m1) + b2 * (x2[i] - m2)); se += r * r }
        return sqrt(se / n)
    }

    fun median(v: List<Double>): Double? {
        if (v.isEmpty()) return null
        val s = v.sorted(); val m = s.size / 2
        return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2
    }

    /** Median absolute deviation, scaled to match a standard deviation for normal data. */
    fun mad(v: List<Double>): Double? {
        val med = median(v) ?: return null
        return median(v.map { abs(it - med) })?.times(1.4826)
    }

    // ---- Features of one ride ---------------------------------------------------------------------------

    fun extractFeatures(name: String, s: Series, zones: ZoneSet): RideFeatures {
        val n = s.n
        val speedSm = centeredMean(s.speed, s.seg, 1)
        val elevSm = centeredMean(s.elev, s.seg, 5)
        val gradeSm = centeredMean(s.grade, s.seg, 5)

        var movingS = 0L; var distM = 0.0
        for (i in 0 until n) {
            if (s.seg[i] < 0) continue
            movingS++
            if (i > 0 && s.seg[i - 1] == s.seg[i]) {
                val dd = if (!s.dist[i].isNaN() && !s.dist[i - 1].isNaN()) (s.dist[i] - s.dist[i - 1]).toDouble()
                    else if (!s.speed[i].isNaN()) s.speed[i] / 3.6 * (s.elapsed[i] - s.elapsed[i - 1]) else 0.0
                distM += dd.coerceIn(0.0, 30.0 * (s.elapsed[i] - s.elapsed[i - 1]))
            }
        }
        val climbM = climbOver(elevSm, s.seg, 0, n - 1)
        val avgSpeed = if (movingS > 0) distM / movingS * 3.6 else 0.0
        val climbRate = if (distM > 0) (climbM / (distM / 1000.0)).coerceIn(0.0, 60.0) else 0.0

        var hrCount = 0L; var warmSum = 0.0; var warmN = 0
        var below = 0L; var inZ = 0L; var above = 0L
        var cadCount = 0L; var cadSum = 0.0; var cadN = 0
        var climbCadSum = 0.0; var climbCadN = 0
        for (i in 0 until n) {
            if (s.cad[i] > 0f) cadCount++
            if (s.seg[i] < 0) continue
            val h = s.hr[i]
            if (!h.isNaN()) {
                hrCount++
                when { h < zones.hrLow -> below++; h > zones.hrHigh -> above++; else -> inZ++ }
                if (s.elapsed[i] >= WARMUP_SKIP_S) { warmSum += h; warmN++ }
            }
            if (s.cad[i] > 0f) {
                cadSum += s.cad[i]; cadN++
                if (gradeSm[i] >= STEEP_GRADE_PCT) { climbCadSum += s.cad[i]; climbCadN++ }
            }
        }

        // Cardiac drift: speed per beat, first half against second half (by count, after 5 min)
        var driftPct: Double? = null; var driftValid = false
        val d = (0 until n).filter { s.seg[it] >= 0 && s.elapsed[it] >= DRIFT_WARMUP_SKIP_S && !s.hr[it].isNaN() && !speedSm[it].isNaN() }
        if (movingS >= DRIFT_MIN_MOVING_S && d.size >= 600) {
            val half = d.size / 2
            val a = d.subList(0, half); val b = d.subList(half, d.size)
            val s1 = a.map { speedSm[it].toDouble() }.average(); val h1 = a.map { s.hr[it].toDouble() }.average()
            val s2 = b.map { speedSm[it].toDouble() }.average(); val h2 = b.map { s.hr[it].toDouble() }.average()
            if (s1 > 0 && h1 > 0 && h2 > 0) {
                val ef1 = s1 / h1; val ef2 = s2 / h2
                driftPct = (ef1 - ef2) / ef1 * 100.0
                val cr1 = climbRateOver(s, elevSm, a.first(), a.last())
                val cr2 = climbRateOver(s, elevSm, b.first(), b.last())
                driftValid = abs(s2 - s1) / s1 <= 0.20 && abs(cr1 - cr2) <= 8.0
            }
        }

        val lagHrSpeed = estimateLagSeconds(speedSm, s.hr, s.seg)
        val lagHrCad = estimateLagSeconds(centeredMean(s.cad, s.seg, 1), s.hr, s.seg)
        return RideFeatures(
            name = name, startMs = s.startMs, bike = s.bike, imported = s.imported,
            movingS = movingS, distanceM = distM, climbM = climbM, avgSpeedKmh = avgSpeed, climbRateMPKm = climbRate,
            meanHrWarm = if (warmN > 0) warmSum / warmN else Double.NaN, hrCount = hrCount,
            hrCoverage = if (movingS > 0) hrCount.toDouble() / movingS else 0.0,
            cadCount = cadCount, meanCad = if (cadN > 0) cadSum / cadN else null,
            climbCadMean = if (climbCadN >= MIN_CLIMB_CAD_SAMPLES) climbCadSum / climbCadN else null,
            climbCadSamples = climbCadN, driftPct = driftPct, driftValid = driftValid,
            hrZones = Triple(below, inZ, above),
            bestTauS = bestTau(speedSm, gradeSm, s.hr, s.seg, s.elapsed),
            hrSpeedLagS = lagHrSpeed?.first, hrSpeedLagR = lagHrSpeed?.second,
            hrCadLagS = lagHrCad?.first, hrCadLagR = lagHrCad?.second,
        )
    }

    /** Climb in steps of [CLIMB_STEP_M] of smoothed elevation over rows [from]..[to], restarting at pauses. */
    private fun climbOver(elevSm: FloatArray, seg: IntArray, from: Int, to: Int): Double {
        var climb = 0.0; var ref = Float.NaN; var lastSeg = -2
        for (i in from..to) {
            val e = elevSm[i]
            if (seg[i] < 0 || e.isNaN()) continue
            if (seg[i] != lastSeg) { ref = e; lastSeg = seg[i]; continue }
            if (e - ref >= CLIMB_STEP_M) { climb += e - ref; ref = e } else if (ref - e >= CLIMB_STEP_M) ref = e
        }
        return climb
    }

    private fun climbRateOver(s: Series, elevSm: FloatArray, from: Int, to: Int): Double {
        var dist = 0.0
        for (i in from + 1..to) {
            if (s.seg[i] < 0 || s.seg[i - 1] != s.seg[i]) continue
            if (!s.dist[i].isNaN() && !s.dist[i - 1].isNaN()) dist += (s.dist[i] - s.dist[i - 1]).coerceAtLeast(0f)
            else if (!s.speed[i].isNaN()) dist += s.speed[i] / 3.6
        }
        return if (dist > 0) climbOver(elevSm, s.seg, from, to) / (dist / 1000.0) else 0.0
    }

    // ---- Layer 1: gatekeeper --------------------------------------------------------------------------

    /** Why a ride can't be learned from or compared, or null when it can. */
    fun disqualify(f: RideFeatures): String? = when {
        f.movingS < MIN_MOVING_S -> "short_ride"
        f.hrCount < MIN_HR_SAMPLES -> "few_hr_samples"
        f.hrCoverage < MIN_HR_COVERAGE -> "low_hr_coverage"
        f.distanceM < MIN_DISTANCE_M -> "short_distance"
        f.avgSpeedKmh !in MIN_AVG_SPEED_KMH..MAX_AVG_SPEED_KMH -> "speed_out_of_range"
        !f.meanHrWarm.isFinite() || f.meanHrWarm !in 60.0..220.0 -> "no_warm_hr"
        else -> null
    }

    /** A bike's qualifying rides before [beforeMs], newest first, at most [MAX_MODEL_RIDES]. With [includeNoBike],
     *  a named bike also learns from rides recorded without a bike; named bikes never mix with each other. */
    fun trainingRides(all: Collection<RideFeatures>, bike: String, beforeMs: Long, includeNoBike: Boolean = false): List<RideFeatures> =
        all.filter { (it.bike == bike || (includeNoBike && bike.isNotEmpty() && it.bike.isEmpty())) &&
                it.startMs < beforeMs && disqualify(it) == null }
            .sortedByDescending { it.startMs }.take(MAX_MODEL_RIDES)

    fun recencyWeight(ageDays: Double) = 0.5.pow(max(0.0, ageDays) / RECENCY_HALF_LIFE_DAYS).coerceIn(0.1, 1.0)

    // ---- Layer 2: ridge regression baseline ----------------------------------------------------------

    class TrainRow(val speed: Double, val climb: Double, val hr: Double, val w: Double)
    class Fit(val w0: Double, val w1: Double, val w2: Double, val usedClimb: Boolean)

    /** Weighted ridge regression in standardized space; null when speed barely varies or the maths fails. */
    fun fitCore(rows: List<TrainRow>, lambda: Double = RIDGE_LAMBDA): Fit? {
        if (rows.size < 2) return null
        val wSum = rows.sumOf { it.w }
        if (wSum <= 0) return null
        val m1 = rows.sumOf { it.w * it.speed } / wSum
        val m2 = rows.sumOf { it.w * it.climb } / wSum
        val my = rows.sumOf { it.w * it.hr } / wSum
        val sd1 = sqrt(rows.sumOf { it.w * (it.speed - m1).pow(2) } / wSum)
        val sd2 = sqrt(rows.sumOf { it.w * (it.climb - m2).pow(2) } / wSum)
        if (sd1 < MIN_SPEED_STD_KMH) return null
        var s11 = 0.0; var s22 = 0.0; var s12 = 0.0; var s1y = 0.0; var s2y = 0.0
        val useClimb = sd2 >= MIN_CLIMB_STD_MPKM
        for (r in rows) {
            val z1 = (r.speed - m1) / sd1; val z2 = if (useClimb) (r.climb - m2) / sd2 else 0.0; val yt = r.hr - my
            s11 += r.w * z1 * z1; s22 += r.w * z2 * z2; s12 += r.w * z1 * z2; s1y += r.w * z1 * yt; s2y += r.w * z2 * yt
        }
        val fit = if (!useClimb) {
            val b1 = s1y / (s11 + lambda)
            val w1 = b1 / sd1
            Fit(my - w1 * m1, w1, 0.0, false)
        } else {
            val a = s11 + lambda; val dd = s22 + lambda; val b = s12
            val det = a * dd - b * b
            if (abs(det) < 1e-9) return null
            val b1 = (dd * s1y - b * s2y) / det; val b2 = (a * s2y - b * s1y) / det
            val w1 = b1 / sd1; val w2 = b2 / sd2
            Fit(my - w1 * m1 - w2 * m2, w1, w2, true)
        }
        return fit.takeIf { it.w0.isFinite() && it.w1.isFinite() && it.w2.isFinite() }
    }

    /** Fit plus leave-one-ride-out errors: model's MAE and RMSE, and the RMSE of always predicting the mean. */
    class FitWithLoo(val fit: Fit, val looMae: Double, val looRmse: Double, val constRmse: Double)

    fun fitModel(rows: List<TrainRow>, lambda: Double = RIDGE_LAMBDA): FitWithLoo? {
        if (rows.size < MIN_MODEL_RIDES) return null
        val fit = fitCore(rows, lambda) ?: return null
        var ae = 0.0; var se = 0.0; var seConst = 0.0; var k = 0
        for (i in rows.indices) {
            val rest = rows.filterIndexed { j, _ -> j != i }
            val f = fitCore(rest, lambda) ?: continue
            val r = rows[i]
            val e = r.hr - (f.w0 + f.w1 * r.speed + f.w2 * r.climb)
            val mean = rest.sumOf { it.w * it.hr } / rest.sumOf { it.w }
            ae += abs(e); se += e * e; seConst += (r.hr - mean).pow(2); k++
        }
        if (k == 0) return null
        return FitWithLoo(fit, ae / k, sqrt(se / k), sqrt(seConst / k))
    }

    fun buildModel(bike: String, training: List<RideFeatures>, refMs: Long, lambda: Double = RIDGE_LAMBDA): BaselineModel? {
        val rows = training.map {
            TrainRow(it.avgSpeedKmh, it.climbRateMPKm, it.meanHrWarm, recencyWeight((refMs - it.startMs) / 86_400_000.0))
        }
        val f = fitModel(rows, lambda) ?: return null
        val eff = training.map { it.avgSpeedKmh / it.meanHrWarm }
        val cc = training.mapNotNull { it.climbCadMean }
        return BaselineModel(
            bike = bike, qualifyingCount = training.size, importedCount = training.count { it.imported },
            usedClimbFeature = f.fit.usedClimb, w0 = f.fit.w0, w1Speed = f.fit.w1, w2Climb = f.fit.w2,
            speedMin = training.minOf { it.avgSpeedKmh }, speedMax = training.maxOf { it.avgSpeedKmh },
            climbMin = training.minOf { it.climbRateMPKm }, climbMax = training.maxOf { it.climbRateMPKm },
            looMaeBpm = f.looMae, looRmseBpm = f.looRmse, constRmseBpm = f.constRmse,
            effMedian = median(eff) ?: 0.0, effMad = mad(eff) ?: 0.0,
            climbCadMedian = if (cc.size >= 5) median(cc) else null, climbCadMad = if (cc.size >= 5) mad(cc) else null,
            medianBestTauS = median(training.mapNotNull { it.bestTauS?.toDouble() })?.roundToInt(),
        )
    }

    // ---- Layer 3: interpreter -----------------------------------------------------------------------------

    /** Why the model can't be trusted for this ride, or null. */
    fun modelGate(m: BaselineModel, f: RideFeatures): String? {
        if (m.looMaeBpm > MAX_LOO_MAE_BPM) return "high_error"
        if (m.looRmseBpm > m.constRmseBpm) return "worse_than_mean"
        if (m.w1Speed < -0.5) return "non_physical_slope"
        val sPad = max(2.0, EXTRAPOLATION_MARGIN * (m.speedMax - m.speedMin))
        if (f.avgSpeedKmh < m.speedMin - sPad || f.avgSpeedKmh > m.speedMax + sPad) return "extrapolation"
        if (m.usedClimbFeature) {
            val cPad = max(5.0, EXTRAPOLATION_MARGIN * (m.climbMax - m.climbMin))
            if (f.climbRateMPKm < m.climbMin - cPad || f.climbRateMPKm > m.climbMax + cPad) return "extrapolation"
        }
        if (!m.predict(f.avgSpeedKmh, f.climbRateMPKm).isFinite()) return "invalid_math"
        return null
    }

    /** One report for [current], from [all] rides (only same-bike rides started before it are used). */
    fun interpret(current: RideFeatures, all: Collection<RideFeatures>, zones: ZoneSet, lambda: Double = RIDGE_LAMBDA,
                  includeNoBike: Boolean = false): Report {
        val training = trainingRides(all, current.bike, current.startMs, includeNoBike)
        val noBike = if (current.bike.isEmpty()) 0 else training.count { it.bike.isEmpty() }
        var reason: String? = null
        var model: BaselineModel? = null
        var expected: Double? = null
        val actual = current.meanHrWarm.takeIf { it.isFinite() }
        if (training.size < MIN_MODEL_RIDES) reason = "cold_start (${training.size}/$MIN_MODEL_RIDES)"
        else {
            reason = disqualify(current)
            if (reason == null) {
                model = buildModel(current.bike, training, current.startMs, lambda)
                if (model == null) reason = "no_model"
            }
            if (reason == null && model != null) reason = modelGate(model, current)
            if (reason == null && model != null && actual != null) {
                val e = model.predict(current.avgSpeedKmh, current.climbRateMPKm)
                expected = e
                val delta = actual - e
                if (abs(delta) >= MIN_DELTA_BPM && abs(delta) >= MIN_DELTA_SIGMA * model.looRmseBpm) {
                    val headline = "Heart rate averaged ${actual.roundToInt()} bpm, about ${abs(delta).roundToInt()} bpm " +
                        "${if (delta < 0) "lower" else "higher"} than usual for this pace and climbing on this bike."
                    val detail = "Usual for a ride like this: about ${e.roundToInt()} bpm, from ${model.qualifyingCount} earlier rides."
                    return Report(current.name, current.bike, headline, detail, Kind.BASELINE_DELTA, null, e, actual, delta,
                        model, current, model.qualifyingCount, model.importedCount, noBike)
                }
                reason = "within_normal"
            }
        }
        // Single-ride notes
        val learning = if (training.size < MIN_MODEL_RIDES)
            "Learning your usual on this bike: ${training.size} of $MIN_MODEL_RIDES rides." else null
        val (below, inZ, above) = current.hrZones
        val hrTotal = below + inZ + above
        val zoneLine = if (hrTotal > 0)
            "${(inZ * 100.0 / hrTotal).roundToInt()}% of this ride was in your heart rate zone (${zones.hrLow} to ${zones.hrHigh} bpm)." else null
        val drift = current.driftPct
        val (kind, headline, detail) = when {
            current.driftValid && drift != null && abs(drift) >= DRIFT_NOTE_PCT -> Triple(Kind.CARDIAC_DRIFT,
                "Heart rate ${if (drift > 0) "rose" else "fell"} relative to speed in the second half (about ${abs(drift).roundToInt()}%).",
                learning ?: "From a steady stretch of 30 minutes or more; the first 5 minutes are left out.")
            current.climbCadMean != null && current.climbCadMean < zones.cadLow -> Triple(Kind.CLIMB_CADENCE,
                "On climbs of ${STEEP_GRADE_PCT.roundToInt()}% and steeper, cadence averaged ${current.climbCadMean.roundToInt()} rpm, " +
                    "below your zone of ${zones.cadLow} to ${zones.cadHigh}.",
                learning ?: "From ${current.climbCadSamples} seconds of climbing.")
            learning != null && hrTotal > 0 -> Triple(Kind.LEARNING, learning, zoneLine)
            zoneLine != null -> Triple(Kind.ZONE_SUMMARY, zoneLine, null)
            else -> Triple(Kind.LEARNING, null, null)   // no heart rate: nothing to say
        }
        return Report(current.name, current.bike, headline, detail, kind, reason, expected, actual,
            if (expected != null && actual != null) actual - expected else null,
            model, current, training.size, training.count { it.imported }, noBike)
    }

    // ---- Diagnostics (behind the card's info button) -------------------------------------------------

    private fun f0(x: Double?) = x?.let { String.format(Locale.US, "%.0f", it) } ?: "-"
    private fun f1(x: Double?) = x?.let { String.format(Locale.US, "%.1f", it) } ?: "-"
    private fun f2(x: Double?) = x?.let { String.format(Locale.US, "%.2f", it) } ?: "-"
    /** Climb rate in the chosen units: m per km, or ft per mile. */
    fun climbRateText(mPerKm: Double) = String.format(Locale.US, "%.0f %s/%s", Units.h(mPerKm) / Units.d(1000.0), Units.height, Units.dist)
    private fun lagText(s: Int?, r: Double?) = if (s == null) "inconclusive" else "$s s (r ${f2(r)})"

    fun diagnostics(f: RideFeatures, m: BaselineModel?, reason: String?, expected: Double?, actual: Double?,
                    count: Int, imported: Int, noBike: Int = 0, feel: String? = null): String = buildString {
        append("Bike: ${if (f.bike.isEmpty()) "No bike" else f.bike}\n")
        append("Engine version $MODEL_VERSION\n\n")
        append("Earlier qualifying rides on this bike: $count (imported from files: $imported" +
            (if (noBike > 0) ", without a bike: $noBike" else "") + ")\n")
        if (m != null) {
            append("Climb term used: ${if (m.usedClimbFeature) "yes" else "no (climb rates too alike)"}\n")
            append("Model: HR = ${f1(m.w0)} + ${f2(m.w1Speed)} x speed (km/h) + ${f2(m.w2Climb)} x climb (m/km)\n")
            append("Leave-one-out error: ${f1(m.looMaeBpm)} bpm average, ${f1(m.looRmseBpm)} bpm RMS " +
                "(always guessing the average: ${f1(m.constRmseBpm)} bpm)\n")
            append("Seen speeds: ${Units.speed1(m.speedMin)} to ${Units.speed1(m.speedMax)}\n")
            append("Seen climb rates: ${climbRateText(m.climbMin)} to ${climbRateText(m.climbMax)}\n")
            append("Usual speed per beat: ${f2(m.effMedian)} km/h per bpm (spread ${f2(m.effMad)})\n")
            m.climbCadMedian?.let { append("Usual climbing cadence: ${f0(it)} rpm (spread ${f1(m.climbCadMad)})\n") }
        }
        append("\nThis ride: ${Units.speed1(f.avgSpeedKmh)}, climb ${climbRateText(f.climbRateMPKm)}, " +
            "warm heart rate ${f0(f.meanHrWarm.takeIf { it.isFinite() })} bpm, heart rate on ${f0(f.hrCoverage * 100)}% of moving time\n")
        if (expected != null) append("Expected ${f0(expected)} bpm, actual ${f0(actual)}, difference ${f1(actual?.minus(expected))}\n")
        append("Heart rate lag that fits best: ${f.bestTauS?.let { "$it s" } ?: "-"} (usual ${m?.medianBestTauS?.let { "$it s" } ?: "-"})\n")
        append("Heart rate after speed: ${lagText(f.hrSpeedLagS, f.hrSpeedLagR)}\n")
        append("Heart rate after cadence: ${lagText(f.hrCadLagS, f.hrCadLagR)}\n")
        append("Drift: ${f.driftPct?.let { f1(it) + "%" } ?: "-"} (${if (f.driftValid) "steady enough to count" else "not counted"})\n")
        append("Climbing cadence: ${f.climbCadMean?.let { f0(it) + " rpm" } ?: "-"} (${f.climbCadSamples} s on ${STEEP_GRADE_PCT.roundToInt()}%+)\n")
        if (reason != null) append("Comparison not shown: $reason\n")
        if (feel != null) append("Feel: $feel\n")
        append("\nDifferences can come from fitness, heat, fatigue, sleep, hydration, wind or tyre pressure. " +
            "Not medical advice.")
    }

    // ---- On the phone: cache, evaluation, status ------------------------------------------------------

    fun enabled(ctx: Context) = ctx.getSharedPreferences("app", 0).getBoolean("insights", true)
    fun setEnabled(ctx: Context, on: Boolean) = ctx.getSharedPreferences("app", 0).edit().putBoolean("insights", on).apply()
    /** Rides recorded without a bike count for every named bike (on by default: imported rides often have none). */
    fun noBikeOn(ctx: Context) = ctx.getSharedPreferences("app", 0).getBoolean("insightsNoBike", true)
    fun setNoBikeOn(ctx: Context, on: Boolean) = ctx.getSharedPreferences("app", 0).edit().putBoolean("insightsNoBike", on).apply()

    private fun zones() = ZoneSet(Zones.HR_LOW, Zones.HR_HIGH, Zones.CADENCE_LOW, Zones.CADENCE_HIGH)

    /**
     * Every ride's insight numbers, from the ride index; new or changed ride files are read first (each once).
     * Call off the main thread.
     */
    fun allFeatures(ctx: Context): Map<String, RideFeatures> {
        RideIndex.sync(ctx)
        Zones.load(ctx)
        return RideIndex.features(ctx, RideIndex.featuresKey()).mapNotNull { (name, json) ->
            runCatching { fromJson(name, JSONObject(json)) }.getOrNull()?.let { name to it }
        }.toMap()
    }

    /** As stored in the ride index. */
    fun featuresJson(f: RideFeatures): String = toJson(f).toString()

    /** The report for one ride, judged only against earlier rides on its bike; null when off or unreadable. */
    fun evaluate(ctx: Context, rideName: String): Report? {
        if (!enabled(ctx)) return null
        return try {
            val all = allFeatures(ctx)
            val cur = all[rideName] ?: return null
            val app = ctx.applicationContext
            interpret(cur, all.values, zones(), includeNoBike = noBikeOn(ctx))
                .copy(feelLine = { RideFeel.get(app, rideName).line() }).takeIf { it.headline != null }
        } catch (_: Exception) { null }
    }

    /** Works out every ride's insight numbers again from its file. */
    fun rebuildCache(ctx: Context): Int {
        RideIndex.clearFeatures(ctx)
        return allFeatures(ctx).size
    }

    /** Per bike: rides, qualifying rides, the fitted baseline and its errors, and why the others don't count. */
    fun baselineStatus(ctx: Context): String {
        val all = try { allFeatures(ctx) } catch (_: Exception) { return "Couldn't read the rides." }
        if (all.isEmpty()) return "No rides found in Downloads/CloudlessRide yet."
        return buildString {
            val noBike = noBikeOn(ctx)
            for ((bike, rides) in all.values.groupBy { it.bike }.toSortedMap()) {
                append(if (bike.isEmpty()) "No bike" else bike).append("\n")
                val training = trainingRides(all.values, bike, Long.MAX_VALUE, noBike)
                val borrowed = if (bike.isEmpty()) 0 else training.count { it.bike.isEmpty() }
                if (borrowed > 0) append("  Learning also from $borrowed rides without a bike\n")
                val skipped = rides.mapNotNull { disqualify(it) }.groupingBy { it }.eachCount()
                append("  Rides: ${rides.size}, qualifying: ${rides.count { disqualify(it) == null }}" +
                    (if (training.size < rides.count { disqualify(it) == null }) " (latest $MAX_MODEL_RIDES used)" else "") + "\n")
                if (skipped.isNotEmpty()) append("  Not counted: ${skipped.entries.joinToString { "${it.key} ${it.value}" }}\n")
                val rec = training.filter { !it.imported }; val imp = training.filter { it.imported }
                fun climbMed(l: List<RideFeatures>) = median(l.map { it.climbRateMPKm })?.let { climbRateText(it) } ?: "-"
                append("  Recorded: ${rec.size} (median climb ${climbMed(rec)}), imported: ${imp.size} (median climb ${climbMed(imp)})\n")
                val m = if (training.size >= MIN_MODEL_RIDES) buildModel(bike, training, System.currentTimeMillis()) else null
                if (m == null) append("  Baseline: ${if (training.size < MIN_MODEL_RIDES) "learning (${training.size} of $MIN_MODEL_RIDES)" else "not fitted (speeds too alike)"}\n")
                else {
                    append("  HR = ${f1(m.w0)} + ${f2(m.w1Speed)} x speed + ${f2(m.w2Climb)} x climb${if (m.usedClimbFeature) "" else " (speed only)"}\n")
                    append("  Error: ${f1(m.looMaeBpm)} bpm average, ${f1(m.looRmseBpm)} RMS (mean only ${f1(m.constRmseBpm)})" +
                        (if (m.looMaeBpm > MAX_LOO_MAE_BPM) ", too noisy to show" else "") + "\n")
                    append("  Usual heart rate lag: ${m.medianBestTauS?.let { "$it s" } ?: "-"}\n")
                }
                append("\n")
            }
            append("Speeds and climb rates in the model are metric (km/h, m/km).")
        }
    }

    // ---- Feedback log (test): what the rider thought of each shown insight -------------------------------

    private const val LOG = "insights_log.csv"
    const val LOG_HEADER = "model_version,ride_name,bike,qualifying_rides,actual_hr,expected_hr,delta_bpm,loo_mae,loo_rmse," +
        "best_tau_s,hr_speed_lag_s,shown_kind,suppressed_reason,feedback,tag"

    /** One log line. No locations, no route names, no sensor addresses: only these numbers and words. */
    fun feedbackLine(r: Report, feedback: String, tag: String?): String {
        fun clean(x: String?) = x.orEmpty().replace(Regex("[,\\r\\n\"]"), " ").trim()
        fun num(x: Double?, digits: Int) = x?.takeIf { it.isFinite() }?.let { String.format(Locale.US, "%.${digits}f", it) } ?: ""
        return listOf(MODEL_VERSION.toString(), clean(r.rideName), clean(r.bike), r.trainingCount.toString(),
            num(r.actualHr, 1), num(r.expectedHr, 1), num(r.deltaBpm, 1), num(r.model?.looMaeBpm, 2), num(r.model?.looRmseBpm, 2),
            r.features.bestTauS?.toString().orEmpty(), r.features.hrSpeedLagS?.toString().orEmpty(),
            r.kind.name, clean(r.primarySuppressedReason), clean(feedback), clean(tag)).joinToString(",")
    }

    private val given = java.util.Collections.synchronizedSet(HashSet<String>())
    /** Feedback already given for this ride in this run (the card shows "Saved locally" instead of the buttons). */
    fun feedbackGiven(rideName: String) = rideName in given

    fun logFile(ctx: Context) = java.io.File(ctx.filesDir, LOG)

    @Synchronized
    fun logFeedback(ctx: Context, r: Report, feedback: String, tag: String?) {
        given.add(r.rideName)
        try {
            val f = logFile(ctx)
            if (!f.exists() || f.length() == 0L) f.writeText(LOG_HEADER + "\n")
            f.appendText(feedbackLine(r, feedback, tag) + "\n")
        } catch (_: Exception) {}
    }

    @Synchronized
    fun clearLog(ctx: Context) { logFile(ctx).delete(); given.clear() }

    // ---- Cache format ----------------------------------------------------------------------------------

    private fun JSONObject.putN(k: String, v: Number?) = put(k, v ?: JSONObject.NULL)
    private fun JSONObject.dN(k: String) = if (isNull(k)) null else getDouble(k)
    private fun JSONObject.iN(k: String) = if (isNull(k)) null else getInt(k)

    private fun toJson(f: RideFeatures) = JSONObject()
        .put("start", f.startMs).put("bike", f.bike).put("imp", f.imported)
        .put("mov", f.movingS).put("dist", f.distanceM).put("climb", f.climbM)
        .put("spd", f.avgSpeedKmh).put("cr", f.climbRateMPKm)
        .putN("hrw", f.meanHrWarm.takeIf { it.isFinite() }).put("hrn", f.hrCount).put("hrc", f.hrCoverage)
        .put("cadn", f.cadCount).putN("cad", f.meanCad)
        .putN("ccad", f.climbCadMean).put("ccadn", f.climbCadSamples)
        .putN("drift", f.driftPct).put("driftOk", f.driftValid)
        .put("zb", f.hrZones.first).put("zi", f.hrZones.second).put("za", f.hrZones.third)
        .putN("tau", f.bestTauS).putN("lagS", f.hrSpeedLagS).putN("lagSr", f.hrSpeedLagR)
        .putN("lagC", f.hrCadLagS).putN("lagCr", f.hrCadLagR)

    private fun fromJson(name: String, o: JSONObject) = RideFeatures(
        name = name, startMs = o.getLong("start"), bike = o.getString("bike"), imported = o.getBoolean("imp"),
        movingS = o.getLong("mov"), distanceM = o.getDouble("dist"), climbM = o.getDouble("climb"),
        avgSpeedKmh = o.getDouble("spd"), climbRateMPKm = o.getDouble("cr"),
        meanHrWarm = o.dN("hrw") ?: Double.NaN, hrCount = o.getLong("hrn"), hrCoverage = o.getDouble("hrc"),
        cadCount = o.getLong("cadn"), meanCad = o.dN("cad"),
        climbCadMean = o.dN("ccad"), climbCadSamples = o.getInt("ccadn"),
        driftPct = o.dN("drift"), driftValid = o.getBoolean("driftOk"),
        hrZones = Triple(o.getLong("zb"), o.getLong("zi"), o.getLong("za")),
        bestTauS = o.iN("tau"), hrSpeedLagS = o.iN("lagS"), hrSpeedLagR = o.dN("lagSr"),
        hrCadLagS = o.iN("lagC"), hrCadLagR = o.dN("lagCr"),
    )
}
