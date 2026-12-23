package io.github.cloudlessride

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

/**
 * The handlebar screen.
 * Power: pure black background (OLED pixels off), screen held at 60 Hz, redrawn once a second.
 * Riding: six equal cells with shape icons; double-tap a cell to enlarge it, double-tap again to go back;
 * long-press CLIMB to hide its number. Only Stop is shown while riding.
 */
class MainActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private val dp by lazy { resources.displayMetrics.density }
    private var screenKeptOn = false
    private var debugOn = false

    private lateinit var pills: SensorPills
    private lateinit var grid: LinearLayout
    private lateinit var focusHolder: LinearLayout
    private lateinit var focusStrip: LinearLayout
    private lateinit var stripClimb: TextView
    private lateinit var stripHr: TextView
    private lateinit var stripCad: TextView
    private lateinit var stripSpeed: TextView
    private lateinit var offBanner: TextView
    private lateinit var summaryBox: ScrollView
    private lateinit var summaryContent: LinearLayout
    private lateinit var progress: ProgressLine
    private lateinit var status: TextView
    /** The resting heart rate note before a ride (from Health Connect, when on), or null. */
    private lateinit var restNote: TextView
    /** GPS running now (warm-up or ride), as last drawn: the sensor details give a fix age only then. */
    private var gpsOn = false
    private var restNoteText: String? = null
    private lateinit var startBtn: Button
    private lateinit var stopBtn: Button
    private lateinit var goalsBtn: Button
    private lateinit var bikeBtn: Button
    private lateinit var menuBtn: Button

    private lateinit var hrCell: MetricView
    private lateinit var cadCell: MetricView
    private lateinit var speedCell: MetricView
    private lateinit var climbCell: MetricView
    private lateinit var timeCell: MetricView
    private lateinit var distCell: MetricView
    // Extra tiles (chosen on the Display screen)
    private lateinit var avgSpeedCell: MetricView
    private lateinit var movingCell: MetricView
    private lateinit var ascentCell: MetricView
    private lateinit var elevCell: MetricView
    private lateinit var avgHrCell: MetricView
    private lateinit var clockCell: MetricView
    private lateinit var allCells: Map<MetricView.Kind, MetricView>
    private var gridSignature = ""
    private var needsSizing = false       // set when the grid's rows change: size the tiles after the next layout
    private val clockFmt = java.time.format.DateTimeFormatter.ofPattern("HH:mm")

    private var focused: MetricView? = null
    private var wasRiding = false
    private var focusedFrom: Pair<LinearLayout, Int>? = null
    /** Back closes the ride summary while it shows (registered only then, so Back otherwise works as usual). */
    private val backClosesSummary = android.window.OnBackInvokedCallback { closeSummary() }
    private var backRegistered = false
    private lateinit var summaryX: TextView
    private var summaryFor: String? = null
    private var summaryMsg: String? = null
    private var summaryUnits = ""          // rebuild the summary when the units change
    /** The insight for the summary shown after Stop: worked out once per ride, off the main thread. */
    private var insightFor: String? = null
    private var insight: RideInsights.Report? = null
    /** This week's long ride from the plan; null when there is no long-ride goal. */
    private var goalKm: Int? = null
    private var history: List<RideStats> = emptyList()

    // Last 60 s of speed and cadence, for the trend arrows.
    private val speedHist = ArrayDeque<Double>()
    private val cadHist = ArrayDeque<Double>()

    private val runtimePermissions = arrayOf(
        Manifest.permission.BLUETOOTH_SCAN,
        Manifest.permission.BLUETOOTH_CONNECT,
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.POST_NOTIFICATIONS
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Zones.load(this)
        Units.load(this)
        lowestRefreshRate()
        setContentView(buildUi())
        holdSplash()
        // Bring the ride index up to date in the background, so Progress and rides open without waiting
        if (!RideState.recording) RideIndex.syncInBackground(this)
        val missing = missingPermissions()
        if (missing.isNotEmpty()) requestPermissions(missing, 1) else askHealthConnect()
    }

    /** Whenever Android shows the splash screen (the app opening fresh, also while still in memory), keep it
     *  until its animation has played, then fade it out. The app draws underneath meanwhile. */
    private fun holdSplash() {
        splashScreen.setOnExitAnimationListener { view ->
            // Animations turned off in Android's settings: nothing to wait for
            if (!android.animation.ValueAnimator.areAnimatorsEnabled()) { view.remove(); return@setOnExitAnimationListener }
            val start = view.iconAnimationStart
            val length = view.iconAnimationDuration
            val left = if (start != null && length != null)
                java.time.Duration.between(java.time.Instant.now(), start.plus(length)).toMillis() else 0L
            view.postDelayed({
                view.animate().alpha(0f).setDuration(150).withEndAction { view.remove() }.start()
            }, left.coerceIn(0L, SPLASH_MS))
        }
    }

    /** Pick the slowest refresh rate at the current resolution (60 Hz on the Pixel 7). */
    private fun lowestRefreshRate() {
        val d = display ?: return
        val current = d.mode
        val slowest = d.supportedModes
            .filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
            .minByOrNull { it.refreshRate } ?: return
        window.attributes = window.attributes.apply { preferredDisplayModeId = slowest.modeId }
    }

    private fun missingPermissions() = runtimePermissions.filter {
        checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
    }.toTypedArray()

    private fun askHealthConnect() {
        if (!HealthConnectWriter.hasPermission(this))
            requestPermissions(arrayOf(HealthConnectWriter.PERMISSION), 2)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (requestCode == 1) {
            val blocked = missingPermissions().filter { !shouldShowRequestPermissionRationale(it) }
            if (blocked.isNotEmpty())
                toast("Some permissions are blocked. Allow Nearby devices, Location (precise) and Notifications in Settings > Apps > Cloudless Ride.")
            askHealthConnect()
        }
        if (requestCode == 2 && !HealthConnectWriter.hasPermission(this))
            toast("No Health Connect permission: cadence stays in the CSV. You can allow it later in Settings > Health Connect.")
    }

    // GPS warm-up: while this screen is open before a ride, GPS runs so the light can turn
    // green before you start. It stops when you leave the screen; the ride takes over at Start.
    private var gpsWarmup = false
    private var resumed = false
    private val warmupListener = android.location.LocationListener { loc ->
        if (loc.hasAccuracy()) RideState.gpsFix(loc.accuracy)
    }

    private fun startGpsWarmup() {
        if (gpsWarmup || RideState.recording) return
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        val request = android.location.LocationRequest.Builder(1000L)
            .setQuality(android.location.LocationRequest.QUALITY_HIGH_ACCURACY).build()
        try {
            getSystemService(android.location.LocationManager::class.java)
                .requestLocationUpdates(android.location.LocationManager.GPS_PROVIDER, request, mainExecutor, warmupListener)
            gpsWarmup = true
        } catch (_: Exception) {}
    }

    private fun stopGpsWarmup() {
        if (!gpsWarmup) return
        try { getSystemService(android.location.LocationManager::class.java).removeUpdates(warmupListener) } catch (_: Exception) {}
        gpsWarmup = false
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        // The rider's zones (may have changed on the Rider settings screen) and the units (Display)
        Zones.load(this)
        Units.load(this)
        if (::hrCell.isInitialized) {
            allCells.values.forEach { it.label = it.kind.label }
            // Keep the labels that show a tile's own mode
            if (climbCell.hidden) climbCell.label = "CLIMB (hidden)"
            if (distCell.northUp) distCell.label = "${Units.DIST} (N\u2191)"
        }
        // The debug log switch lives in About
        debugOn = getSharedPreferences("app", 0).getBoolean("debug", false)
        DebugLog.enabled = debugOn
        // The tile choice (may have changed on the Display screen)
        if (::grid.isInitialized && TileStore.signature(this) != gridSignature) buildGrid()
        if (::hrCell.isInitialized) {
            hrCell.zoneLow = Zones.HR_LOW; hrCell.zoneHigh = Zones.HR_HIGH
            cadCell.zoneLow = Zones.CADENCE_LOW; cadCell.zoneHigh = Zones.CADENCE_HIGH
        }
        startGpsWarmup()
        if (!RideState.recording) RideState.route = RouteStore.load(this)
        val gs = GoalStore.current(this)
        goalsBtn.text = if (gs.active.isEmpty()) "Goals: none" else "Goals: ${gs.active.size}"
        SensorStore.migrate(this)
        bikeBtn.text = BikeStore.active(this).name
        reloadHistory()
        // This morning's resting heart rate against the usual (Health Connect, only when turned on and allowed)
        restNoteText = null
        if (RestingHr.noteOn(this) && RestingHr.active(this)) RestingHr.read(this) { s -> restNoteText = s?.note }
        handler.post(refresh)
    }
    override fun onPause() {
        super.onPause()
        resumed = false
        handler.removeCallbacks(refresh)
        stopGpsWarmup()
        // A fix from before leaving would show as "GPS lost" on return; start fresh instead.
        if (!RideState.recording) RideState.gpsAccuracyM = null
    }

    private fun reloadHistory() {
        history = try { HistoryStore.load(this) } catch (_: Exception) { emptyList() }
        goalKm = Plan.next(history, System.currentTimeMillis(), Plan.settings(this))?.km
    }

    private val refresh = object : Runnable {
        override fun run() {
            update()
            handler.postDelayed(this, 1000)
        }
    }

    private fun update() {
        val s = RideState
        val now = SystemClock.elapsedRealtime()
        val riding = s.recording

        // A new ride: forget anything held from the last one.
        if (riding && !wasRiding) allCells.values.forEach { it.reset() }
        wasRiding = riding

        hrCell.show(s.heartRate?.toString(), Zones.color(s.heartRate, Zones.HR_LOW, Zones.HR_HIGH), now, zone = s.heartRate)
        cadCell.show(s.cadence?.toString(), Zones.color(s.cadence, Zones.CADENCE_LOW, Zones.CADENCE_HIGH), now, zone = s.cadence)
        speedCell.show(s.speedKmh?.let { String.format(Locale.US, "%.1f", Units.s(it)) }, Color.WHITE, now)
        speedCell.label = if (s.speedSource == "wheel") "${Units.SPEED} (wheel)" else Units.SPEED
        climbCell.show(s.gradePct?.let { String.format(Locale.US, "%+.0f%%", it) }, Color.WHITE, now, grade = s.gradePct)
        val t = s.elapsedS
        distCell.show(String.format(Locale.US, "%.1f", Units.d(s.distanceM)), Color.WHITE, now)

        // Goals inside their cells (only while riding with goals set)
        val gp = if (riding) s.goals.associateBy { it.goal.type } else emptyMap()
        fun hmText(min: Int) = GoalSet.hm(min)
        val turn = gp[GoalType.TURN_AROUND]
        val timeGoal = gp[GoalType.MOVING_TIME]
        val turnByTime = turn != null && turn.goal.byTime
        if (timeGoal != null || turnByTime) {
            // With a time goal the TIME cell counts moving time, the time that counts toward it.
            val mv = s.movingS
            timeCell.label = "MOVING"
            timeCell.show(String.format(Locale.US, "%d:%02d:%02d", mv / 3600, (mv / 60) % 60, mv % 60), Color.WHITE, now)
            timeCell.subText = listOfNotNull(
                timeGoal?.let { "of ${hmText(it.goal.value)}" },
                if (turnByTime) "turn ${hmText(turn!!.goal.value)}" else null
            ).joinToString(" \u00B7 ")
            timeCell.goalFraction = timeGoal?.fraction ?: if (turnByTime) turn!!.fraction else null
        } else {
            timeCell.label = "TIME"
            timeCell.show(String.format(Locale.US, "%d:%02d:%02d", t / 3600, (t / 60) % 60, t % 60), Color.WHITE, now)
            timeCell.subText = null; timeCell.goalFraction = null
        }
        val distGoal = gp[GoalType.DISTANCE]
        val turnByKm = turn != null && !turn.goal.byTime
        distCell.subText = if (s.route == null) listOfNotNull(
            distGoal?.let { "of ${Units.kmText(it.goal.value)}" },
            if (turnByKm) "turn at ${Units.kmText(turn!!.goal.value)}" else null
        ).joinToString(" \u00B7 ").ifEmpty { null } else null
        distCell.goalFraction = if (s.route == null) (distGoal?.fraction ?: if (turnByKm) turn!!.fraction else null) else null
        hrCell.subText = gp[GoalType.HR_ZONE]?.let { "zone ${it.current.toInt()}/${it.goal.value} min" }
        cadCell.subText = gp[GoalType.CADENCE]?.let { "${it.goal.rpm}+ ${it.current.toInt()}/${it.goal.value} min" }
        val elev = s.elevationM?.let { Units.height0(it) } ?: if (riding) "-- ${Units.height}" else null
        val climbGoal = gp[GoalType.CLIMB]?.let { "\u2191${Units.h(it.current).toInt()}/${Units.mToShown(it.goal.value)}" }
        climbCell.subText = listOfNotNull(elev, climbGoal).joinToString(" \u00B7 ").ifEmpty { null }

        // Extra tiles
        val mv = s.movingS
        avgSpeedCell.show(if (riding && mv > 0) String.format(Locale.US, "%.1f", Units.s(s.distanceM / mv * 3.6)) else null, Color.WHITE, now)
        movingCell.show(String.format(Locale.US, "%d:%02d:%02d", mv / 3600, (mv / 60) % 60, mv % 60), Color.WHITE, now)
        ascentCell.show(if (riding) String.format(Locale.US, "%.0f", Units.h(s.climbM)) else null, Color.WHITE, now)
        elevCell.show(s.elevationM?.let { String.format(Locale.US, "%.0f", Units.h(it)) }, Color.WHITE, now)
        val avgHr = if (riding) s.hrAvg else null
        avgHrCell.show(avgHr?.toString(), Zones.color(avgHr, Zones.HR_LOW, Zones.HR_HIGH), now)
        clockCell.show(java.time.LocalTime.now().format(clockFmt), Color.WHITE, now)
        // Goal bars also on the alternative tiles, if those are the ones chosen
        movingCell.subText = timeGoal?.let { "of ${hmText(it.goal.value)}" }
        movingCell.goalFraction = timeGoal?.fraction
        ascentCell.subText = gp[GoalType.CLIMB]?.let { "of ${Units.mText(it.goal.value)}" }
        ascentCell.goalFraction = gp[GoalType.CLIMB]?.fraction

        // Trend arrows: last 10 s compared with the last 60 s.
        if (riding) {
            push(speedHist, s.speedKmh); push(cadHist, s.cadence?.toDouble())
        } else { speedHist.clear(); cadHist.clear() }
        speedCell.trend = trend(speedHist)
        cadCell.trend = trend(cadHist)

        // Sensor pills, version when not riding
        pills.hrState = SensorPills.stateOf(s.hrStatus)
        pills.cadState = SensorPills.stateOf(s.cscStatus)
        pills.hrBattery = s.hrBattery
        pills.cadBattery = s.cscBattery
        pills.showSpd = if (riding) s.spdPaired else SensorStore.address(this, SensorStore.SPD) != null
        pills.spdState = SensorPills.stateOf(s.spdStatus)
        pills.spdBattery = s.spdBattery
        // GPS warm-up only on the ready-to-ride screen: never during a ride (the service runs
        // GPS then; this also closes the gap right after Start), and not while the summary shows.
        // Decided before the GPS pill is drawn, so the pill shows this tick's state.
        val summaryShowing = !riding && s.summary != null && RideState.summaryClosedFor != s.summary?.name
        if (riding || summaryShowing) stopGpsWarmup()
        else if (resumed && !gpsWarmup) startGpsWarmup()
        val acc = s.gpsAccuracyM
        val age = now - s.gpsFixAt
        val gpsActive = gpsWarmup || riding
        gpsOn = gpsActive
        pills.gpsState = SensorPills.gpsState(acc, age, gpsActive)
        pills.gpsLabel = when {
            !gpsActive -> "GPS off"
            acc == null -> "GPS \u2026"
            age > 5000 -> "GPS lost"
            else -> "GPS ${Units.accuracy(acc)}"
        }
        pills.rightText = if (riding) (s.goals.firstOrNull()?.let { GoalTracker.label(it) } ?: goalKm?.let { "plan ${Units.kmText(it)}" } ?: "")
                          else ""   // the version is in About
        pills.contentDescription = "Sensors: heart rate ${s.hrStatus}, cadence ${s.cscStatus}" +
            (if (pills.showSpd) ", speed ${s.spdStatus}" else "") + ", ${pills.gpsLabel}. Tap for details."
        pills.refresh()

        // Progress toward today's goal
        val m = s.matcher
        // Progress line: the first goal if any, else the route, else the plan's long ride (if there is a goal)
        val firstGoal = s.goals.firstOrNull()
        val plan = goalKm
        val fraction = when {
            riding && firstGoal != null -> firstGoal.fraction
            riding && m != null && m.state != RouteMatcher.State.TO_ROUTE -> 1f - m.remainingM / m.route.totalM
            plan != null -> (s.distanceM / 1000 / plan).toFloat()
            else -> null
        }
        progress.kind = when {
            riding && firstGoal != null -> ProgressLine.Kind.GOAL
            riding && m != null && m.state != RouteMatcher.State.TO_ROUTE -> ProgressLine.Kind.ROUTE
            else -> ProgressLine.Kind.PLAN
        }
        progress.visibility = if (riding && fraction != null) View.VISIBLE else View.INVISIBLE
        progress.fraction = fraction ?: 0f

        // Route reference in the DISTANCE cell, off-route banner, enlarged-map strip
        distCell.routeMode = s.route != null
        distCell.trackMode = riding && s.route == null
        distCell.heading = if (riding && Direction.known()) Direction.deg else null
        distCell.headingFresh = Direction.fresh(now)
        distCell.preview = !riding
        distCell.routeText = RouteMap.statusText()
        distCell.invalidate()
        val goalBanner = s.banner
        if (riding && m != null && m.state == RouteMatcher.State.OFF) {
            offBanner.visibility = View.VISIBLE
            offBanner.text = "Off route, ${Units.near(m.distanceM.toDouble())} ${RouteMatcher.compass(m.bearingDeg)}"
        } else if (riding && goalBanner != null && now < s.bannerUntil) {
            offBanner.visibility = View.VISIBLE
            offBanner.text = goalBanner
        } else offBanner.visibility = View.GONE
        val stripOn = focused === distCell && s.route != null && riding
        focusStrip.visibility = if (stripOn) View.VISIBLE else View.GONE
        if (stripOn) {
            stripHr.text = "HR\n${s.heartRate ?: "--"}"
            stripCad.text = "CAD\n${s.cadence ?: "--"}"
            stripSpeed.text = "${Units.SPEED}\n${s.speedKmh?.let { String.format(Locale.US, "%.1f", Units.s(it)) } ?: "--"}"
            val climb = s.nextClimb
            stripClimb.text = if (climb != null) {
                if (climb.first < 100) "climbing: ${Units.height0(climb.second.toDouble())} up"
                else "next climb ${Units.near(climb.first.toDouble())}, ${Units.height0(climb.second.toDouble())} up"
            } else if (m != null) String.format(Locale.US, "%.1f of %s route", Units.d((m.route.totalM - m.remainingM).toDouble()), Units.dist1(m.route.totalM.toDouble()))
            else ""
        }

        // Buttons: only Stop while riding
        startBtn.visibility = if (riding) View.GONE else View.VISIBLE
        goalsBtn.visibility = startBtn.visibility
        bikeBtn.visibility = startBtn.visibility
        menuBtn.visibility = startBtn.visibility
        stopBtn.visibility = if (riding) View.VISIBLE else View.GONE

        // Ride summary after Stop
        val sum = s.summary
        val showSummary = !riding && sum != null && RideState.summaryClosedFor != sum.name
        if (showSummary) {
            val units = "${Units.miles}${Units.feet}"
            if (summaryFor != sum!!.name || summaryMsg != s.message || summaryUnits != units) {
                summaryFor = sum.name; summaryMsg = s.message; summaryUnits = units
                showSummaryOf(sum)
            }
            summaryBox.visibility = View.VISIBLE
            summaryX.visibility = View.VISIBLE
            grid.visibility = View.GONE
            focusHolder.visibility = View.GONE
        } else {
            summaryBox.visibility = View.GONE
            summaryX.visibility = View.GONE
            if (focused == null) grid.visibility = View.VISIBLE else focusHolder.visibility = View.VISIBLE
        }

        if (showSummary != backRegistered) {
            backRegistered = showSummary
            if (showSummary) onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, backClosesSummary)
            else onBackInvokedDispatcher.unregisterOnBackInvokedCallback(backClosesSummary)
        }

        // Status line: only when something needs attention, or Debug is on
        val sensorLine = "Heart rate: ${s.hrStatus}    Cadence: ${s.cscStatus}" +
            if (s.spdPaired) "    Speed: ${s.spdStatus}" else ""
        when {
            debugOn -> {
                status.visibility = View.VISIBLE; status.textSize = 11f
                status.text = "$sensorLine\n${s.message}\n" + DebugLog.last(8)
            }
            !riding && s.message.isNotEmpty() && !showSummary -> {
                status.visibility = View.VISIBLE; status.textSize = 15f
                status.text = s.message
            }
            else -> status.visibility = View.GONE
        }
        // Resting heart rate note: before a ride only (never during one or over the summary)
        val note = restNoteText
        if (!riding && !showSummary && !debugOn && note != null) {
            if (restNote.text != note) restNote.text = note
            restNote.visibility = View.VISIBLE
        } else restNote.visibility = View.GONE

        // Keep the screen on only while riding
        if (riding != screenKeptOn) {
            screenKeptOn = riding
            if (riding) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        if (riding && RideState.summaryClosedFor != null) RideState.summaryClosedFor = null
        if (stopArmedUntil != 0L && now > stopArmedUntil) disarmStop()
    }

    private fun push(q: ArrayDeque<Double>, v: Double?) {
        if (v != null) q.addLast(v)
        while (q.size > 60) q.removeFirst()
    }

    private fun trend(q: ArrayDeque<Double>): Int {
        if (q.size < 30) return 0
        val base = q.average()
        if (base < 1.0) return 0
        val recent = q.toList().takeLast(10).average()
        return when {
            recent > base * 1.05 -> 1
            recent < base * 0.95 -> -1
            else -> 0
        }
    }

    /** The visual summary: goals, tiles, zone bars, heart rate and speed lines, elevation, track. */
    private fun showSummaryOf(st: RideStats) {
        reloadHistory()
        val previous = history.filter { it.startMs < st.startMs }.maxByOrNull { it.startMs }
        summaryContent.removeAllViews()
        summaryContent.addView(SummaryBuilder.build(this, st, RideState.series, RideState.goalLines,
            RideState.routeSummary, previous, Plan.summaryLine(this, history, System.currentTimeMillis()), RideState.message,
            insight?.takeIf { insightFor == st.name && RideInsights.enabled(this) },
            insight?.let { r -> { choice: String, tag: String? -> Thread { RideInsights.logFeedback(this, r, choice, tag) }.start(); Unit } },
            titleEndRoomPx = (52 * dp).toInt()))   // the close button floats over the top end
        if (insightFor != st.name && RideInsights.enabled(this)) {
            insightFor = st.name; insight = null
            Thread {
                val r = RideInsights.evaluate(this, st.name)
                runOnUiThread {
                    // Still showing this ride's summary: add the card
                    if (isFinishing || isDestroyed || r == null || insightFor != st.name || summaryFor != st.name) return@runOnUiThread
                    insight = r
                    showSummaryOf(st)
                }
            }.start()
        }
        RideState.wheelCheck?.let { summaryContent.addView(wheelCheckView(it)) }
    }

    /** Wheel size check after a ride with a speed sensor: offer the corrected size. */
    private fun wheelCheckView(w: WheelCheck): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (14 * dp).toInt(), 0, 0)
        }
        fun line(s: String, size: Float, color: Int) = TextView(this).apply { text = s; textSize = size; setTextColor(color) }
        box.addView(line("WHEEL SIZE CHECK", 12f, Color.rgb(138, 138, 138)).apply { typeface = android.graphics.Typeface.DEFAULT_BOLD })
        val km = Units.dist1(w.gpsM)
        val bike = BikeStore.all(this).firstOrNull { it.id == w.bikeId }
        val pos = bike?.wheelLabel?.let { " ($it wheel)" } ?: ""
        if (kotlin.math.abs(w.percent) <= 2.0) {
            box.addView(line(String.format(Locale.US, "Wheel and GPS agree within %.1f%% over %s. %s%s is set right (%d mm).",
                kotlin.math.abs(w.percent), km, w.bikeName, pos, w.currentMm), 14f, Color.rgb(221, 221, 221)))
            return box
        }
        box.addView(line(String.format(Locale.US, "The wheel read %.1f%% %s than GPS over %s. Set %s%s to %d mm (now %d mm)?",
            kotlin.math.abs(w.percent), if (w.percent > 0) "longer" else "shorter", km, w.bikeName, pos, w.suggestedMm, w.currentMm),
            14f, Color.rgb(221, 221, 221)))
        if (bike != null && bike.circumferenceMm == w.suggestedMm)
            box.addView(line("Saved: ${w.suggestedMm} mm.", 14f, Color.rgb(143, 214, 148)))
        else if (bike != null && bike.circumferenceMm == w.currentMm) box.addView(Button(this).apply {
            text = "Set ${w.suggestedMm} mm"
            setOnClickListener {
                BikeStore.put(this@MainActivity, bike.copy(circumferenceMm = w.suggestedMm))
                text = "Saved: ${w.suggestedMm} mm"; isEnabled = false
            }
        })
        return box
    }

    private fun startRide() {
        val missing = missingPermissions()
        if (missing.isNotEmpty()) { requestPermissions(missing, 1); return }
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
            return toast("Speed needs precise location: Settings > Apps > Cloudless Ride > Location > Use precise location.")
        reloadHistory()
        stopGpsWarmup()   // the ride service runs GPS from here on
        // Once, on the first ride: the hidden gestures
        val app = getSharedPreferences("app", 0)
        if (!app.getBoolean("gestureTip", false)) {
            app.edit().putBoolean("gestureTip", true).apply()
            android.widget.Toast.makeText(this, "Tip: double tap a tile to enlarge it. Tap the sensor pills for details.",
                android.widget.Toast.LENGTH_LONG).show()
        }
        startForegroundService(Intent(this, RideService::class.java).setAction(RideService.ACTION_START))
    }

    // Two taps to stop, so a bump on the road can't end the ride.
    private var stopArmedUntil = 0L

    private fun stopRide() {
        if (stopArmedUntil == 0L) {
            stopArmedUntil = SystemClock.elapsedRealtime() + 3000
            stopBtn.text = "Tap again to stop"
            stopBtn.setTextColor(Zones.AMBER)
            return
        }
        disarmStop()
        startService(Intent(this, RideService::class.java).setAction(RideService.ACTION_STOP))
    }

    private fun disarmStop() { stopArmedUntil = 0L; stopBtn.text = "Stop"; stopBtn.setTextColor(Color.WHITE) }

    /** Back to the ride screen; the summary stays one tap away in Progress. */
    private fun closeSummary() {
        RideState.summaryClosedFor = RideState.summary?.name
        summaryBox.scrollTo(0, 0)
        update()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    // Tap a cell: show it alone, large. Tap again: back to the grid.
    private fun toggleFocus(cell: MetricView) {
        val f = focused
        if (f == null) {
            val row = cell.parent as LinearLayout
            focusedFrom = row to row.indexOfChild(cell)
            row.removeView(cell)
            focusHolder.addView(cell, 0, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            cell.valueSizePx = 0f   // fit the big space
            cell.focusedMode = true
            focused = cell
            grid.visibility = View.GONE
            focusHolder.visibility = View.VISIBLE
        } else {
            focusHolder.removeView(f)
            f.focusedMode = false
            val (row, index) = focusedFrom!!
            row.addView(f, index, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            focused = null
            focusHolder.visibility = View.GONE
            grid.visibility = View.VISIBLE
            grid.post { shareSizes() }
        }
    }

    /** The four main numbers share one size; time and distance each fit their own cell. */
    private fun shareSizes() {
        val shown = allCells.values.filter { it.width > 0 && it.parent != null && !it.focusedMode }
        val main = shown.filter { it.kind.sharesSize }
        if (main.isNotEmpty()) {
            val sz = main.minOf { it.fittingSize(it.width, it.height) }
            main.forEach { it.valueSizePx = sz; it.invalidate() }
        }
        shown.filter { !it.kind.sharesSize }.forEach {
            it.valueSizePx = it.fittingSize(it.width, it.height); it.invalidate()
        }
    }

    /** Lay out the chosen tiles, two per row, in the chosen order. */
    private fun buildGrid() {
        if (focused != null) focused?.let { toggleFocus(it) }
        for (i in 0 until grid.childCount) (grid.getChildAt(i) as? LinearLayout)?.removeAllViews()
        grid.removeAllViews()
        allCells.values.forEach { (it.parent as? ViewGroup)?.removeView(it) }
        for (pair in TileStore.shown(this).mapNotNull { allCells[it] }.chunked(2)) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEach { row.addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)) }
            grid.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        gridSignature = TileStore.signature(this)
        // The grid's own size doesn't change, so its layout listener needs telling to size the new rows.
        needsSizing = true
        grid.requestLayout()
    }

    /** Everything else, off-ride: rounded card rows with an icon, label and \u203A. */
    private fun mainMenu() {
        val items = listOf<Triple<String, Ui.Icon, () -> Unit>>(
            Triple("Progress", Ui.Icon.PROGRESS) { startActivity(Intent(this, HistoryActivity::class.java)) },
            Triple("Route", Ui.Icon.ROUTE) { routeMenu() },
            Triple("Rider settings", Ui.Icon.RIDER) { startActivity(Intent(this, RiderActivity::class.java)) },
            Triple("Bikes", Ui.Icon.BIKES) { startActivity(Intent(this, BikesActivity::class.java)) },
            Triple("Sensors", Ui.Icon.SENSORS) { startActivity(Intent(this, SensorsActivity::class.java)) },
            Triple("Display", Ui.Icon.DISPLAY) { startActivity(Intent(this, DisplayActivity::class.java)) },
            Triple("About", Ui.Icon.ABOUT) { startActivity(Intent(this, AboutActivity::class.java)) }
        ) + if (RideState.recording) emptyList<Triple<String, Ui.Icon, () -> Unit>>()   // never while a ride is recording
            else listOf(Triple<String, Ui.Icon, () -> Unit>("Close app", Ui.Icon.CLOSE) { closeApp() })
        val notScreens = setOf("Close app")   // rows that act here rather than open a screen: no ›
        val pad = (16 * dp).toInt()
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        val dialog = android.app.AlertDialog.Builder(this)
            .setView(android.widget.ScrollView(this).apply { addView(list) })
            .create()
        items.forEachIndexed { i, (label, icon, action) ->
            list.addView(Ui.row(this, label, null, icon, chevron = label !in notScreens) { dialog.dismiss(); action() }, Ui.cardParams(this, if (i == 0) 0 else 8))
        }
        dialog.show()
    }

    /** Close the app: leave the screen and drop it from recent apps. The ride service isn't stopped:
     *  it runs only during a ride and while it sends cadence to Health Connect afterwards, then stops itself. */
    private fun closeApp() {
        if (RideState.recording) return
        finishAndRemoveTask()
    }

    /** The sensor pills' details, on tap: one line per sensor. */
    private fun sensorDetails() {
        val s = RideState
        val riding = s.recording
        val now = android.os.SystemClock.elapsedRealtime()
        // How old each sensor's last reading is (real ages, nothing estimated); Bluetooth sensors only run during a ride
        fun age(at: Long): String {
            if (at == 0L) return "no reading yet"
            val sec = (now - at) / 1000
            return if (sec >= 120) "${sec / 60} min ago" else "$sec s ago"
        }
        fun ble(at: Long) = if (riding) ", last reading ${age(at)}" else ""
        val lines = mutableListOf(
            "Heart rate: ${s.hrStatus}" + (s.hrBattery?.let { ", battery $it%" } ?: "") + ble(s.hrAtMs),
            "Cadence: ${s.cscStatus}" + (s.cscBattery?.let { ", battery $it%" } ?: "") + ble(s.cscAtMs))
        if (pills.showSpd) lines.add("Speed: ${s.spdStatus}" + (s.spdBattery?.let { ", battery $it%" } ?: "") + ble(s.spdAtMs))
        lines.add(pills.gpsLabel + if (gpsOn) ", last fix ${age(s.gpsFixAt)}" else "")
        android.app.AlertDialog.Builder(this)
            .setTitle("Sensors")
            .setMessage(lines.joinToString("\n"))
            .setPositiveButton("OK", null)
            .apply { if (!riding) setNeutralButton("Sensors screen") { _, _ -> startActivity(Intent(this@MainActivity, SensorsActivity::class.java)) } }
            .show()
    }

    /** Pick the bike for the next ride, or open the Bikes screen. */
    private fun bikeMenu() {
        val bikes = BikeStore.all(this)
        val active = BikeStore.active(this)
        val items = bikes.map { (if (it.id == active.id) "\u2713 " else "    ") + it.name } + "Edit bikes\u2026"
        android.app.AlertDialog.Builder(this)
            .setTitle("Bike for the next ride")
            .setItems(items.toTypedArray()) { _, i ->
                if (i < bikes.size) { BikeStore.setActive(this, bikes[i].id); bikeBtn.text = bikes[i].name }
                else startActivity(Intent(this, BikesActivity::class.java))
            }
            .show()
    }

    // Route: load a GPX as a reference for the ride, or remove it.
    private fun routeMenu() {
        val current = RouteStore.load(this)
        val items = if (current != null) arrayOf("Load another route", "Remove route") else arrayOf("Load a route (GPX file)")
        android.app.AlertDialog.Builder(this)
            .setTitle(current?.let { "${it.name}, ${Units.dist1(it.totalM.toDouble())}" } ?: "No route loaded")
            .setItems(items) { _, which ->
                if (which == 0) {
                    val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                    }
                    @Suppress("DEPRECATION")
                    startActivityForResult(pick, PICK_ROUTE)
                } else {
                    RouteStore.clear(this); RideState.route = null
                    distCell.northUp = false; distCell.label = Units.DIST
                    toast("Route removed.")
                }
            }
            .show()
    }

    @Deprecated("Plain Activity result, no library needed")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK_ROUTE || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val fileName = try {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        } catch (_: Exception) { null }
        val route = try {
            contentResolver.openInputStream(uri)?.use { RouteStore.save(this, it, fileName?.substringBeforeLast('.') ?: "Route") }
        } catch (_: Exception) { null }
        if (route == null) { toast("No route points found in that file. Choose a .gpx route or track."); return }
        if (!RideState.recording) RideState.route = route
        toast(String.format(Locale.US, "Route loaded: %s, %s%s", route.name, Units.dist1(route.totalM.toDouble()),
            if (RideState.recording) ". It applies from the next ride." else ""))
    }

    private companion object {
        const val PICK_ROUTE = 10
        // The splash animation's length: the same 0.6 s as DUR in tools/make_graphics.py and
        // windowSplashScreenAnimationDuration in themes.xml (after it, splash_icon only repeats pedalling)
        const val SPLASH_MS = 600L
    }

    private fun buildUi(): LinearLayout {
        debugOn = getSharedPreferences("app", 0).getBoolean("debug", false)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            // Android 15+ draws apps edge to edge, so keep clear of the status and navigation bars.
            setOnApplyWindowInsetsListener { v, insets ->
                val b = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding((12 * dp).toInt(), b.top + (8 * dp).toInt(), (12 * dp).toInt(), b.bottom + (8 * dp).toInt())
                insets
            }
        }

        pills = SensorPills(this)
        root.addView(pills, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (34 * dp).toInt()))
        // Tap the pills for the sensors' details (instead of a text line while riding)
        pills.isClickable = true
        pills.setOnClickListener { sensorDetails() }
        offBanner = TextView(this).apply {
            setBackgroundColor(Zones.AMBER); setTextColor(Color.rgb(58, 38, 0))
            textSize = 18f; gravity = android.view.Gravity.CENTER
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(0, (8 * dp).toInt(), 0, (8 * dp).toInt())
            visibility = View.GONE
        }
        root.addView(offBanner)

        // Every tile is created; the Display screen chooses which 4, 6 or 8 the grid shows.
        hrCell = MetricView(this, MetricView.Kind.HR).apply { zoneLow = Zones.HR_LOW; zoneHigh = Zones.HR_HIGH }
        cadCell = MetricView(this, MetricView.Kind.CADENCE).apply { zoneLow = Zones.CADENCE_LOW; zoneHigh = Zones.CADENCE_HIGH }
        speedCell = MetricView(this, MetricView.Kind.SPEED)
        climbCell = MetricView(this, MetricView.Kind.CLIMB)
        timeCell = MetricView(this, MetricView.Kind.TIME)
        distCell = MetricView(this, MetricView.Kind.DISTANCE)
        avgSpeedCell = MetricView(this, MetricView.Kind.AVG_SPEED)
        movingCell = MetricView(this, MetricView.Kind.MOVING)
        ascentCell = MetricView(this, MetricView.Kind.ASCENT)
        elevCell = MetricView(this, MetricView.Kind.ELEVATION)
        avgHrCell = MetricView(this, MetricView.Kind.AVG_HR)
        clockCell = MetricView(this, MetricView.Kind.CLOCK)
        val cells = listOf(hrCell, cadCell, speedCell, climbCell, timeCell, distCell,
            avgSpeedCell, movingCell, ascentCell, elevCell, avgHrCell, clockCell)
        allCells = cells.associateBy { it.kind }
        // Double-tap to enlarge a cell (a single brush or bump on rough roads does nothing).
        // Long-press CLIMB to hide or show its number (it is always recorded).
        climbCell.hidden = getSharedPreferences("app", 0).getBoolean("hideClimb", false)
        climbCell.label = if (climbCell.hidden) "CLIMB (hidden)" else "CLIMB"
        cells.forEach { c ->
            val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent) = true
                override fun onDoubleTap(e: MotionEvent): Boolean { toggleFocus(c); return true }
                override fun onLongPress(e: MotionEvent) {
                    if (c === distCell && (RideState.route != null || RideState.recording)) {
                        distCell.northUp = !distCell.northUp
                        distCell.label = if (distCell.northUp) "${Units.DIST} (N\u2191)" else Units.DIST
                        distCell.invalidate()
                        return
                    }
                    if (c !== climbCell) return
                    climbCell.hidden = !climbCell.hidden
                    getSharedPreferences("app", 0).edit().putBoolean("hideClimb", climbCell.hidden).apply()
                    climbCell.label = if (climbCell.hidden) "CLIMB (hidden)" else "CLIMB"
                }
            })
            c.setOnTouchListener { _, e -> detector.onTouchEvent(e) }
        }

        grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        buildGrid()
        grid.addOnLayoutChangeListener { _, l, t, r, b, oL, oT, oR, oB ->
            if (needsSizing || r - l != oR - oL || b - t != oB - oT) {
                needsSizing = false
                grid.post { shareSizes() }
            }
        }

        focusHolder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        fun stripText(size: Float) = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = size; gravity = android.view.Gravity.CENTER
            fontFeatureSettings = "tnum"
        }
        stripClimb = stripText(14f).apply { setTextColor(Color.rgb(190, 190, 190)) }
        stripHr = stripText(22f); stripCad = stripText(22f); stripSpeed = stripText(22f)
        focusStrip = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(stripClimb)
            addView(LinearLayout(context).apply {
                listOf(stripHr, stripCad, stripSpeed).forEach {
                    addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                }
            })
        }
        focusHolder.addView(focusStrip)

        summaryContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((6 * dp).toInt(), (8 * dp).toInt(), (6 * dp).toInt(), (8 * dp).toInt())
        }
        val closeSummary = Button(this).apply {
            text = "Close summary"
            setOnClickListener { closeSummary() }
        }
        summaryBox = ScrollView(this).apply {
            visibility = View.GONE
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(summaryContent); addView(closeSummary)
            })
        }

        val content = FrameLayout(this)
        val full = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        content.addView(grid, full)
        content.addView(focusHolder, FrameLayout.LayoutParams(full))
        content.addView(summaryBox, FrameLayout.LayoutParams(full))
        // Close (X), top right, always in reach while the summary scrolls under it
        summaryX = TextView(this).apply {
            text = "\u2715"; textSize = 20f; setTextColor(Color.rgb(220, 220, 220))
            gravity = android.view.Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(Color.rgb(38, 38, 38))
            }
            contentDescription = "Close summary"
            isClickable = true; isFocusable = true
            visibility = View.GONE
            setOnClickListener { closeSummary() }
        }
        content.addView(summaryX, FrameLayout.LayoutParams((48 * dp).toInt(), (48 * dp).toInt(),
            android.view.Gravity.TOP or android.view.Gravity.END).apply { topMargin = (4 * dp).toInt(); marginEnd = (4 * dp).toInt() })
        root.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        progress = ProgressLine(this)
        root.addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (14 * dp).toInt()).apply {
            leftMargin = (6 * dp).toInt(); rightMargin = (6 * dp).toInt()
        })

        restNote = TextView(this).apply {
            setTextColor(Color.LTGRAY); textSize = 15f; setPadding(0, (8 * dp).toInt(), 0, 0); visibility = View.GONE
        }
        root.addView(restNote)
        status = TextView(this).apply { setTextColor(Color.LTGRAY); textSize = 15f; setPadding(0, (8 * dp).toInt(), 0, (8 * dp).toInt()) }
        root.addView(status)

        fun button(text: String, onClick: (View) -> Unit) = Button(this).apply {
            this.text = text
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { onClick(it) }
        }
        startBtn = button("Start") { startRide() }
        stopBtn = button("Stop") { stopRide() }
        goalsBtn = button("Goals") { startActivity(Intent(this@MainActivity, GoalsActivity::class.java)) }
        bikeBtn = button("Bike") { bikeMenu() }.apply { setSingleLine(true); ellipsize = android.text.TextUtils.TruncateAt.END }
        menuBtn = button("Menu") { mainMenu() }
        // Start (or Stop) gets its own full-width row; Goals, Bike and Menu share the next, so labels don't wrap.
        root.addView(LinearLayout(this).apply { addView(startBtn); addView(stopBtn) })
        root.addView(LinearLayout(this).apply { addView(goalsBtn); addView(bikeBtn); addView(menuBtn) })

        return root
    }
}
