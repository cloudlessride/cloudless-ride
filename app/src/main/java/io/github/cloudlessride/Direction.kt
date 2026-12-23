package io.github.cloudlessride

/**
 * Your direction of travel during a ride, for the distance tile and the route map.
 * One source today: the GPS course, which is only reliable while moving (above about 5 km/h).
 * A sensor compass (a watch, say) can be added later as another [Source] without changing the tile.
 */
object Direction {
    enum class Source { GPS }

    /** Last known direction in degrees from north, clockwise; NaN before the first reading of a ride. */
    @Volatile var deg = Float.NaN; private set
    /** elapsedRealtime of the last reading, 0 if none. */
    @Volatile var at = 0L; private set
    @Volatile var source: Source? = null; private set

    /** A reading counts as fresh for this long; after that the tile dims it (slow or stopped). */
    const val FRESH_MS = 5000L

    fun update(degrees: Float, from: Source, nowMs: Long) {
        if (degrees.isNaN()) return
        deg = normalize(degrees); source = from; at = nowMs
    }

    fun reset() { deg = Float.NaN; at = 0L; source = null }

    fun known() = !deg.isNaN()
    fun fresh(nowMs: Long) = at != 0L && nowMs - at < FRESH_MS

    /** 0 up to (not including) 360. */
    fun normalize(degrees: Float): Float {
        val d = degrees % 360f
        return if (d < 0f) d + 360f else d
    }

    /** Eight-point compass letters: N, NE, E, SE, S, SW, W, NW. */
    fun compass(degrees: Float): String =
        arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")[((normalize(degrees) + 22.5f) / 45f).toInt() % 8]

    /** Spoken form, for TalkBack. */
    fun spoken(degrees: Float): String = when (compass(degrees)) {
        "N" -> "north"; "NE" -> "north-east"; "E" -> "east"; "SE" -> "south-east"
        "S" -> "south"; "SW" -> "south-west"; "W" -> "west"; else -> "north-west"
    }
}
