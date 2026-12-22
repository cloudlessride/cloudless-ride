package io.github.cloudlessride

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.File

/**
 * What the app knows about each ride, in one table (SQLite, built into Android; no library). In the app's
 * private storage and not in backups: everything here can be rebuilt from the ride files, which stay the
 * only source of truth (Downloads/CloudlessRide).
 *
 * One row per ride: its file's size and date, whether the file is still there and readable, the ride's
 * summary (Progress) and its insight numbers (with the engine version and zones they were worked out with).
 *
 * The rule: each ride file is read once, and again only if its size or date changes (or the insight engine
 * or zones change). A file that can't be read is remembered and not tried again until it changes. When a
 * ride's file is gone, its row stays, as Progress always kept a deleted ride's figures; its insight numbers
 * stop counting, so deleting a bad ride's file takes it out of the baseline.
 */
object RideIndex {
    private const val DB = "rides.db"
    private val RIDE_DIR = Environment.DIRECTORY_DOWNLOADS + "/CloudlessRide/"

    private class Helper(ctx: Context) : SQLiteOpenHelper(ctx, DB, null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("""CREATE TABLE rides (
                name TEXT PRIMARY KEY,
                size INTEGER, modified INTEGER,
                present INTEGER NOT NULL DEFAULT 1,
                readable INTEGER NOT NULL DEFAULT 1,
                summary TEXT,
                features TEXT, features_key TEXT)""")
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            // Derived data only: start again and rebuild from the ride files.
            db.execSQL("DROP TABLE IF EXISTS rides"); onCreate(db)
        }
    }

    @Volatile private var helper: Helper? = null
    private fun db(ctx: Context): SQLiteDatabase =
        (helper ?: synchronized(this) { helper ?: Helper(ctx.applicationContext).also { helper = it } }).writableDatabase

    // ---- What to do with one file (pure, so it can be checked off the phone) --------------------------

    class Row(val size: Long?, val modified: Long?, val readable: Boolean, val hasSummary: Boolean, val featuresKey: String?)
    class FileInfo(val name: String, val uri: Uri?, val size: Long, val modified: Long)
    enum class Need { NOTHING, FEATURES, ALL }

    /** NOTHING: known and current. FEATURES: summary kept, insight numbers to (re)work out. ALL: read everything. */
    fun decide(row: Row?, file: FileInfo, key: String): Need {
        if (row == null) return Need.ALL
        val changed = row.size != file.size || row.modified != file.modified
        if (!changed && !row.readable) return Need.NOTHING          // unreadable: not tried again until it changes
        if (!changed && row.featuresKey == key) return Need.NOTHING
        return if (row.hasSummary) Need.FEATURES else Need.ALL
    }

    fun featuresKey() = "${RideInsights.MODEL_VERSION}|${Zones.HR_LOW}-${Zones.HR_HIGH}-${Zones.CADENCE_LOW}-${Zones.CADENCE_HIGH}"

    // ---- Moving over from the old files (once) --------------------------------------------------------

    /** history.csv into the table (kept as history.csv.old for one version); the old insight cache goes. */
    @Volatile private var migrated = false

    @Synchronized
    fun migrate(ctx: Context) {
        if (migrated) return
        migrated = true
        val old = File(ctx.filesDir, "history.csv")
        File(ctx.filesDir, "insights_cache.json").delete()
        if (!old.exists()) return
        val lines = try { old.readLines() } catch (_: Exception) { return }
        val db = db(ctx)
        db.beginTransaction()
        try {
            for (line in lines) {
                val s = RideStats.fromLine(line) ?: continue
                db.insertWithOnConflict("rides", null, ContentValues().apply {
                    put("name", s.name); put("summary", line); putNull("size"); putNull("modified")
                }, SQLiteDatabase.CONFLICT_IGNORE)
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        val kept = File(ctx.filesDir, "history.csv.old")
        kept.delete()
        if (!old.renameTo(kept)) old.delete()
    }

    // ---- Summaries (Progress) -------------------------------------------------------------------------

    fun summaries(ctx: Context): List<String> {
        migrate(ctx)
        val out = ArrayList<String>()
        db(ctx).rawQuery("SELECT summary FROM rides WHERE summary IS NOT NULL", null).use { c ->
            while (c.moveToNext()) out.add(c.getString(0))
        }
        return out
    }

    /** Sets a ride's summary, keeping what else is known about it. */
    fun putSummary(ctx: Context, name: String, line: String) {
        migrate(ctx)
        val db = db(ctx)
        val v = ContentValues().apply { put("summary", line) }
        if (db.update("rides", v, "name = ?", arrayOf(name)) == 0) {
            db.insert("rides", null, v.apply { put("name", name); putNull("size"); putNull("modified") })
        }
    }

    /** Replaces many summaries at once (all or nothing), as after recounting the zones. */
    fun putSummaries(ctx: Context, lines: List<Pair<String, String>>) {
        val db = db(ctx)
        db.beginTransaction()
        try {
            for ((name, line) in lines) db.update("rides", ContentValues().apply { put("summary", line) }, "name = ?", arrayOf(name))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    // ---- Insight numbers ------------------------------------------------------------------------------

    /** Insight numbers (JSON) worked out with [key], by ride name. Only rides whose file is still there: deleting
     *  a bad ride's file takes it out of the baseline (Progress keeps its figures). */
    fun features(ctx: Context, key: String): Map<String, String> {
        val out = HashMap<String, String>()
        db(ctx).rawQuery("SELECT name, features FROM rides WHERE present = 1 AND features IS NOT NULL AND features_key = ?", arrayOf(key)).use { c ->
            while (c.moveToNext()) out[c.getString(0)] = c.getString(1)
        }
        return out
    }

    /** Forget the insight numbers (they are worked out again at the next sync). */
    fun clearFeatures(ctx: Context) {
        db(ctx).execSQL("UPDATE rides SET features = NULL, features_key = NULL")
    }

    // ---- Keeping the table up to date with the ride files ---------------------------------------------

    private fun files(ctx: Context): List<FileInfo> {
        val out = mutableListOf<FileInfo>()
        ctx.contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME, MediaStore.Downloads.SIZE, MediaStore.Downloads.DATE_MODIFIED),
            "${MediaStore.Downloads.RELATIVE_PATH} = ? AND ${MediaStore.Downloads.DISPLAY_NAME} LIKE '%.csv' " +
                "AND ${MediaStore.Downloads.DISPLAY_NAME} NOT LIKE '%_debug.csv'",
            arrayOf(RIDE_DIR), null)?.use { c ->
            while (c.moveToNext()) out.add(FileInfo(c.getString(1).removeSuffix(".csv"),
                ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0)), c.getLong(2), c.getLong(3)))
        }
        return out
    }

    /** One scan at a time; the quick reads and writes above never wait for a scan. */
    private val scanLock = Any()

    /**
     * Reads new and changed ride files (each once), notes the ones that are gone, and returns how many rides
     * got a summary for the first time. Skipped while a ride is recording (its file is still being written).
     * Call off the main thread. A ride saved meanwhile (Stop) keeps its own summary: a scan never replaces one.
     */
    fun sync(ctx: Context): Int = synchronized(scanLock) { scan(ctx) }

    private fun scan(ctx: Context): Int {
        if (RideState.recording) return 0
        migrate(ctx)
        Zones.load(ctx)
        val key = featuresKey()
        val zones = RideInsights.ZoneSet(Zones.HR_LOW, Zones.HR_HIGH, Zones.CADENCE_LOW, Zones.CADENCE_HIGH)
        val db = db(ctx)
        val rows = HashMap<String, Row>()
        db.rawQuery("SELECT name, size, modified, readable, summary IS NOT NULL, features_key FROM rides", null).use { c ->
            while (c.moveToNext()) rows[c.getString(0)] = Row(
                if (c.isNull(1)) null else c.getLong(1), if (c.isNull(2)) null else c.getLong(2),
                c.getInt(3) != 0, c.getInt(4) != 0, c.getString(5))
        }
        val files = files(ctx)
        var added = 0
        for (f in files) {
            val need = decide(rows[f.name], f, key)
            if (need == Need.NOTHING) continue
            val lines = try {
                ctx.contentResolver.openInputStream(f.uri ?: continue)?.bufferedReader()?.use { it.readLines() }
            } catch (_: Exception) { null }
            val summary = if (need == Need.ALL && lines != null) HistoryStore.parseFile(f.name, lines) else null
            val features = lines?.let { l ->
                try { RideInsights.parse(l.asSequence())?.let { RideInsights.extractFeatures(f.name, it, zones) } } catch (_: Exception) { null }
            }
            val hadSummary = rows[f.name]?.hasSummary == true
            val v = ContentValues().apply {
                put("name", f.name); put("size", f.size); put("modified", f.modified); put("present", 1)
                put("readable", if (lines != null && (summary != null || hadSummary || features != null)) 1 else 0)
                if (summary != null && summary.seconds >= 60) put("summary", summary.toLine())
                if (features != null) { put("features", RideInsights.featuresJson(features)); put("features_key", key) }
                else { putNull("features"); putNull("features_key") }
            }
            // Update first: a ride saved after Stop during this scan already has a row (not in the snapshot)
            if (db.update("rides", v, "name = ?", arrayOf(f.name)) == 0) db.insert("rides", null, v)
            if (!hadSummary && summary != null && summary.seconds >= 60) added++
        }
        // Files that are gone: the ride keeps its figures; rows that were never a ride go.
        val present = files.map { it.name }.toHashSet()
        db.beginTransaction()
        try {
            for ((name, row) in rows) if (name !in present) {
                if (row.hasSummary) db.update("rides", ContentValues().apply { put("present", 0) }, "name = ?", arrayOf(name))
                else db.delete("rides", "name = ?", arrayOf(name))
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        return added
    }

    /** Brings the table up to date once in the background (after the app starts), so screens don't wait. */
    @Volatile private var startedThisRun = false
    fun syncInBackground(ctx: Context) {
        if (startedThisRun) return
        startedThisRun = true
        val app = ctx.applicationContext
        Thread { try { sync(app) } catch (_: Exception) {} }.apply { priority = Thread.MIN_PRIORITY }.start()
    }
}
