package io.github.cloudlessride

import io.github.cloudlessride.RideInsights.Kind
import io.github.cloudlessride.RideInsights.RideFeatures
import io.github.cloudlessride.RideInsights.TrainRow
import io.github.cloudlessride.RideInsights.ZoneSet
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

/** The checks from the insights plan (section 4.1). They run on GitHub before every build, not on the phone. */
class RideInsightsTest {

    private val zones = ZoneSet(115, 130, 80, 95)
    private val day = 86_400_000L

    @After fun metric() = Units.use(miles = false, feet = false)

    /** A ride that passes the gatekeeper, with the given speed, climb rate and warm heart rate. */
    private fun ride(i: Int, speed: Double, climb: Double, hr: Double, bike: String = "Road", startDay: Int = i) = RideFeatures(
        name = "r$i", startMs = 1_700_000_000_000L + startDay * day, bike = bike, imported = false,
        movingS = 3600, distanceM = speed * 1000, climbM = climb * speed, avgSpeedKmh = speed, climbRateMPKm = climb,
        meanHrWarm = hr, hrCount = 3500, hrCoverage = 0.97, cadCount = 3400, meanCad = 85.0,
        climbCadMean = null, climbCadSamples = 0, driftPct = null, driftValid = false,
        hrZones = Triple(500L, 2500L, 500L), bestTauS = 30, hrSpeedLagS = null, hrSpeedLagR = null, hrCadLagS = null, hrCadLagR = null,
    )

    private fun speedOf(i: Int) = 15.0 + (i * 7 % 16)
    private fun climbOf(i: Int) = (i * 11 % 31).toDouble()
    private fun trueHr(s: Double, c: Double) = 70 + 2.5 * s + 0.8 * c

    // 1. Ridge regression accuracy
    @Test fun ridgeRecoversTheBaseline() {
        val rows = (0 until 25).map { TrainRow(speedOf(it), climbOf(it), trueHr(speedOf(it), climbOf(it)), 1.0) }
        val exact = RideInsights.fitCore(rows, lambda = 0.0)!!
        assertEquals(70.0, exact.w0, 1e-6); assertEquals(2.5, exact.w1, 1e-6); assertEquals(0.8, exact.w2, 1e-6)
        val ridge = RideInsights.fitCore(rows)!!   // lambda 1
        val errors = rows.map { abs(it.hr - (ridge.w0 + ridge.w1 * it.speed + ridge.w2 * it.climb)) }
        assertTrue("mean error ${errors.average()}", errors.average() < 1.0)
        assertTrue("worst error ${errors.max()}", errors.max() < 2.0)
    }

    // 2. Collinearity and flat-ride fallback
    @Test fun flatRidesUseSpeedOnlyAndSameSpeedGivesNoModel() {
        val flat = (0 until 10).map { TrainRow(speedOf(it), 5.0, trueHr(speedOf(it), 5.0), 1.0) }
        val f = RideInsights.fitCore(flat)!!
        assertFalse(f.usedClimb)
        assertTrue(f.w0.isFinite() && f.w1.isFinite() && f.w2 == 0.0)
        val sameSpeed = (0 until 10).map { TrainRow(20.0, climbOf(it), trueHr(20.0, climbOf(it)), 1.0) }
        assertNull(RideInsights.fitCore(sameSpeed))
    }

    // 3. Exponential lag filter: ~63% after one time constant, restarts after a pause
    @Test fun exponentialLagStepAndRestart() {
        val x = FloatArray(80) { if (it < 5) 0f else 10f }
        val seg = IntArray(80) { if (it < 60) 0 else 1 }
        val y = RideInsights.exponentialLag(x, seg, 30)
        assertEquals(6.3, y[5 + 29].toDouble(), 0.3)          // 30 steps after the step
        assertEquals(10.0, y[60].toDouble(), 1e-6)            // new segment: starts from the input again
        assertEquals(x.toList(), RideInsights.exponentialLag(x, seg, 0).toList())
    }

    // 4. Cross-correlation lag
    @Test fun crossCorrelationFindsTwentySecondsAndNothingInNoise() {
        val rnd = Random(7)
        val n = 3000
        val noise = DoubleArray(n) { rnd.nextDouble(-1.0, 1.0) }
        val speed = FloatArray(n) { i -> (20 + (maxOf(0, i - 4)..i).map { noise[it] }.average() * 5).toFloat() }
        val hr = FloatArray(n) { i -> (100 + 2 * speed[maxOf(0, i - 20)] + rnd.nextDouble(-0.2, 0.2)).toFloat() }
        val seg = IntArray(n)
        val lag = RideInsights.estimateLagSeconds(speed, hr, seg)
        assertNotNull(lag)
        assertTrue("lag ${lag!!.first}", abs(lag.first - 20) <= 2)
        val unrelated = FloatArray(n) { (120 + rnd.nextDouble(-5.0, 5.0)).toFloat() }
        assertNull(RideInsights.estimateLagSeconds(speed, unrelated, seg))
    }

    // 5. Gatekeepers and guardrails
    @Test fun coldStartGivesALearningNote() {
        val earlier = (0 until 5).map { ride(it, speedOf(it), climbOf(it), trueHr(speedOf(it), climbOf(it))) }
        val r = RideInsights.interpret(ride(50, 20.0, 10.0, 130.0), earlier, zones)
        assertEquals(Kind.LEARNING, r.kind)
        assertTrue(r.primarySuppressedReason!!.startsWith("cold_start (5/8)"))
        assertNotNull(r.headline)
    }

    @Test fun noisyBaselineIsHighError() {
        val earlier = (0 until 12).map { val s = speedOf(it); ride(it, s, 10.0, 70 + 2.5 * s + if (it % 2 == 0) 15 else -15) }
        val r = RideInsights.interpret(ride(50, 20.0, 10.0, 150.0), earlier, zones)
        assertEquals("high_error", r.primarySuppressedReason)
        assertTrue(r.kind != Kind.BASELINE_DELTA)
    }

    @Test fun fallingHeartRateWithSpeedIsNonPhysical() {
        val earlier = (0 until 12).map { val s = speedOf(it); ride(it, s, 10.0, 200 - 3 * s) }
        val r = RideInsights.interpret(ride(50, 20.0, 10.0, 160.0), earlier, zones)
        assertEquals("non_physical_slope", r.primarySuppressedReason)
    }

    @Test fun farOutsideTheSeenSpeedsIsExtrapolation() {
        val earlier = (0 until 12).map { val s = speedOf(it); ride(it, s, 10.0, trueHr(s, 10.0)) }
        val r = RideInsights.interpret(ride(50, 45.0, 10.0, 190.0), earlier, zones)
        assertEquals("extrapolation", r.primarySuppressedReason)
    }

    @Test fun aClearDifferenceIsShownAndASmallOneIsNot() {
        val earlier = (0 until 20).map { ride(it, speedOf(it), climbOf(it), trueHr(speedOf(it), climbOf(it)) + if (it % 2 == 0) 1 else -1) }
        val higher = RideInsights.interpret(ride(50, 22.0, 12.0, trueHr(22.0, 12.0) + 10), earlier, zones)
        assertEquals(Kind.BASELINE_DELTA, higher.kind)
        assertTrue(higher.headline!!.contains("higher than usual"))
        val usual = RideInsights.interpret(ride(51, 22.0, 12.0, trueHr(22.0, 12.0) + 2), earlier, zones)
        assertEquals("within_normal", usual.primarySuppressedReason)
    }

    @Test fun onlyEarlierRidesOnTheSameBikeCount() {
        val later = (0 until 12).map { ride(100 + it, speedOf(it), climbOf(it), trueHr(speedOf(it), climbOf(it))) }
        val otherBike = (0 until 12).map { ride(it, speedOf(it), climbOf(it), trueHr(speedOf(it), climbOf(it)), bike = "Gravel") }
        val r = RideInsights.interpret(ride(50, 20.0, 10.0, 130.0), later + otherBike, zones)
        assertTrue(r.primarySuppressedReason!!.startsWith("cold_start (0/8)"))
    }

    // 6. Median and MAD resist an outlier
    @Test fun medianAndMadAreRobust() {
        val base = listOf(49.0, 50.0, 51.0, 50.0, 49.5, 50.5, 50.0, 49.0, 51.0)
        val withOutlier = base + 500.0
        val medShift = abs(RideInsights.median(withOutlier)!! - RideInsights.median(base)!!)
        val meanShift = abs(withOutlier.average() - base.average())
        assertTrue(medShift < 1.0 && meanShift > 40.0)
        assertTrue(RideInsights.mad(withOutlier)!! < 2.0)
    }

    // 7. Units change the text only, never the numbers
    @Test fun unitsChangeOnlyTheText() {
        val earlier = (0 until 20).map { ride(it, speedOf(it), climbOf(it), trueHr(speedOf(it), climbOf(it)) + if (it % 2 == 0) 1 else -1) }
        val cur = ride(50, 22.0, 12.0, trueHr(22.0, 12.0) + 10)
        Units.use(miles = false, feet = false)
        val metric = RideInsights.interpret(cur, earlier, zones)
        val metricText = metric.diagnosticsText
        Units.use(miles = true, feet = true)
        val imperial = RideInsights.interpret(cur, earlier, zones)
        assertEquals(metric.expectedHr!!, imperial.expectedHr!!, 1e-9)
        assertEquals(metric.deltaBpm!!, imperial.deltaBpm!!, 1e-9)
        assertEquals(metric.model!!.w1Speed, imperial.model!!.w1Speed, 1e-12)
        assertTrue(metricText.contains("km/h") && metricText.contains("m/km"))
        assertTrue(imperial.diagnosticsText.contains("mph") && imperial.diagnosticsText.contains("ft/mi"))
        // The same report follows a later change of units (the live summary's info sheet)
        assertTrue(metric.diagnosticsText.contains("mph"))
    }

    // 0.30: lags out to 90 s (wrist heart rate can trail by a minute or more)
    @Test fun findsALongWristLag() {
        val rnd = Random(11)
        val n = 3000
        val noise = DoubleArray(n) { rnd.nextDouble(-1.0, 1.0) }
        val speed = FloatArray(n) { i -> (20 + (maxOf(0, i - 4)..i).map { noise[it] }.average() * 5).toFloat() }
        val hr = FloatArray(n) { i -> (100 + 2 * speed[maxOf(0, i - 75)] + rnd.nextDouble(-0.2, 0.2)).toFloat() }
        val lag = RideInsights.estimateLagSeconds(speed, hr, IntArray(n))
        assertNotNull(lag)
        assertTrue("lag ${lag!!.first}", abs(lag.first - 75) <= 2)
        assertTrue(90 in RideInsights.TAU_CANDIDATES_S && 60 in RideInsights.TAU_CANDIDATES_S)
    }

    // 0.30: rides without a bike can count for a named bike; named bikes never mix
    @Test fun noBikeRidesCountForANamedBikeOnlyWhenOn() {
        val imported = (0 until 12).map { ride(it, speedOf(it), climbOf(it), trueHr(speedOf(it), climbOf(it)), bike = "") }
        val gravel = (0 until 12).map { ride(20 + it, speedOf(it), climbOf(it), trueHr(speedOf(it), climbOf(it)), bike = "Gravel") }
        val cur = ride(50, 20.0, 10.0, 130.0, bike = "Road")
        val off = RideInsights.interpret(cur, imported + gravel, zones, includeNoBike = false)
        assertTrue(off.primarySuppressedReason!!.startsWith("cold_start (0/8)"))
        val on = RideInsights.interpret(cur, imported + gravel, zones, includeNoBike = true)
        assertEquals(12, on.trainingCount)
        assertEquals(12, on.trainingNoBike)
        assertTrue(on.diagnosticsText.contains("without a bike: 12"))
    }

    // 0.30: a feedback log line has the planned columns and nothing that could break them
    @Test fun feedbackLineHasTheColumnsAndNoStrayCommas() {
        val earlier = (0 until 20).map { ride(it, speedOf(it), climbOf(it), trueHr(speedOf(it), climbOf(it)) + if (it % 2 == 0) 1 else -1) }
        val r = RideInsights.interpret(ride(50, 22.0, 12.0, trueHr(22.0, 12.0) + 10, bike = "Road, fast"), earlier, zones)
        val line = RideInsights.feedbackLine(r, "Off", "Wind")
        assertEquals(RideInsights.LOG_HEADER.split(',').size, line.split(',').size)
        assertTrue(line.endsWith(",Off,Wind"))
        assertTrue(line.contains(",Road  fast,") || line.contains(",Road fast,"))
    }
}
