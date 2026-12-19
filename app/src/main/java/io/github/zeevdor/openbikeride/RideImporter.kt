package io.github.zeevdor.openbikeride

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns

/**
 * Brings ride files from elsewhere (for example the earlier RideCadence app's
 * Downloads/RideCadence folder) into Downloads/OpenBikeRide, so Progress and the
 * ride summaries can use them. Files are copied, the originals stay where they are.
 */
object RideImporter {
    data class Result(val copied: Int, val skipped: Int, val notRides: Int, val addedToProgress: Int)

    fun import(ctx: Context, uris: List<Uri>): Result {
        var copied = 0; var skipped = 0; var notRides = 0
        val resolver = ctx.contentResolver
        val before = try { HistoryStore.load(ctx).size } catch (_: Exception) { 0 }
        for (uri in uris) {
            val name = displayName(ctx, uri)
            if (name == null || !name.endsWith(".csv") || name.contains("_debug")) { notRides++; continue }
            // Check only the first line before copying anything, so a large non-ride file is never loaded.
            val first = try {
                resolver.openInputStream(uri)?.bufferedReader()?.use { it.readLine() }
            } catch (_: Exception) { null }
            if (first == null || !first.startsWith(RIDE_HEADER)) { notRides++; continue }
            if (exists(ctx, name)) { skipped++; continue }
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "text/csv")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/OpenBikeRide")
            }
            val target = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: continue
            // Stream the copy; if either side can't be opened, remove the empty placeholder.
            val ok = try {
                val input = resolver.openInputStream(uri)
                val output = resolver.openOutputStream(target)
                if (input == null || output == null) { input?.close(); output?.close(); false }
                else { input.use { i -> output.use { o -> i.copyTo(o) } }; true }
            } catch (_: Exception) { false }
            if (ok) copied++ else resolver.delete(target, null, null)
        }
        // Add the new files to the history used by Progress.
        try { HistoryStore.backfill(ctx) } catch (_: Exception) {}
        val after = try { HistoryStore.load(ctx).size } catch (_: Exception) { before }
        return Result(copied, skipped, notRides, after - before)
    }

    private fun displayName(ctx: Context, uri: Uri): String? = try {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (_: Exception) { null }

    /** A ride file of that name that this app already has. */
    private fun exists(ctx: Context, name: String): Boolean =
        ctx.contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Downloads._ID),
            "${MediaStore.Downloads.DISPLAY_NAME} = ?", arrayOf(name), null)?.use { it.count > 0 } ?: false
}
