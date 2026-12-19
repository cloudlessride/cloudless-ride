package io.github.zeevdor.openbikeride

import android.os.SystemClock
import android.util.Log
import java.util.Locale

/**
 * A short diary of what the Bluetooth side is doing, to find out why a sensor
 * doesn't connect or send data. Shown on screen when Debug is on, visible in
 * Android Studio's Logcat (filter "OpenBikeRide") and saved next to each ride.
 */
object DebugLog {
    private val lines = ArrayDeque<String>()
    /** Off: nothing is logged, kept or saved. Set from the Debug switch. */
    @Volatile var enabled = false   // off unless the Debug switch is on
    private var t0 = SystemClock.elapsedRealtime()

    fun reset() = synchronized(lines) { lines.clear(); t0 = SystemClock.elapsedRealtime() }

    fun add(msg: String) {
        if (!enabled) return
        Log.i("OpenBikeRide", msg)
        val t = (SystemClock.elapsedRealtime() - t0) / 1000.0
        synchronized(lines) {
            lines.addLast(String.format(Locale.US, "%6.1f  %s", t, msg))
            while (lines.size > 3000) lines.removeFirst()
        }
    }

    fun last(n: Int) = synchronized(lines) { lines.toList().takeLast(n).joinToString("\n") }
    fun all() = synchronized(lines) { lines.joinToString("\n") }
}

fun ByteArray.hex() = joinToString(" ") { String.format("%02X", it) }
