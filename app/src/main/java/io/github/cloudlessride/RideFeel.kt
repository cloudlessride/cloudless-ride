package io.github.cloudlessride

import android.content.Context

/**
 * How a ride felt: an optional effort (one of four) and optional context tags, set by the rider on the ride
 * summary. Kept in its own settings group "feel", one entry per ride name, as a small JSON value such as
 * {"e":"STEADY","t":["WINDY","HOT"]}; the entry goes when both are cleared. Included in backups with the
 * settings and in the rides table export. Ride files are never changed.
 *
 * The value is written and read here without Android's JSON classes, so the format can be checked off the phone.
 */
object RideFeel {
    enum class Effort(val label: String) { EASY("Easy"), STEADY("Steady"), HARD("Hard"), VERY_HARD("Very hard") }
    /** Context tags. RECOVERY is intent, not feel: a ride kept short and easy on purpose. */
    enum class Tag(val label: String) { WINDY("Windy"), HOT("Hot"), TIRED("Tired"), STRONG("Strong"), RECOVERY("Recovery") }

    data class Feel(val effort: Effort? = null, val tags: Set<Tag> = emptySet()) {
        val isEmpty get() = effort == null && tags.isEmpty()
        /** "Steady (Windy, Hot)", "Windy, Hot" or null. */
        fun line(): String? {
            val t = Tag.values().filter { it in tags }.joinToString(", ") { it.label }
            return when {
                effort != null && t.isNotEmpty() -> "${effort.label} ($t)"
                effort != null -> effort.label
                t.isNotEmpty() -> t
                else -> null
            }
        }
    }

    const val GROUP = "feel"

    /** The stored value, or null when there's nothing to keep. Tags in a fixed order. */
    fun encode(f: Feel): String? {
        if (f.isEmpty) return null
        val parts = mutableListOf<String>()
        f.effort?.let { parts.add("\"e\":\"${it.name}\"") }
        if (f.tags.isNotEmpty()) parts.add("\"t\":[" + Tag.values().filter { it in f.tags }.joinToString(",") { "\"${it.name}\"" } + "]")
        return "{" + parts.joinToString(",") + "}"
    }

    private val effortRe = Regex("\"e\"\\s*:\\s*\"([A-Z_]+)\"")
    private val tagsRe = Regex("\"t\"\\s*:\\s*\\[([^\\]]*)]")
    private val nameRe = Regex("\"([A-Z_]+)\"")

    /** Reads a stored value; anything unknown or damaged is ignored, so the worst case is an empty feel. */
    fun decode(s: String?): Feel {
        if (s.isNullOrBlank()) return Feel()
        val effort = effortRe.find(s)?.groupValues?.get(1)?.let { n -> Effort.values().firstOrNull { it.name == n } }
        val tags = tagsRe.find(s)?.groupValues?.get(1)?.let { list ->
            nameRe.findAll(list).mapNotNull { m -> Tag.values().firstOrNull { it.name == m.groupValues[1] } }.toSet()
        } ?: emptySet()
        return Feel(effort, tags)
    }

    fun get(ctx: Context, rideName: String): Feel =
        decode(ctx.getSharedPreferences(GROUP, 0).getString(rideName, null))

    fun save(ctx: Context, rideName: String, f: Feel) {
        val e = ctx.getSharedPreferences(GROUP, 0).edit()
        encode(f)?.let { e.putString(rideName, it) } ?: e.remove(rideName)
        e.apply()
    }
}
