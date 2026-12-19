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
    data class Result(val copied: Int, val skipped: Int, val notRides: Int)

    fun import(ctx: Context, uris: List<Uri>): Result {
        var copied = 0; var skipped = 0; var notRides = 0
        val resolver = ctx.contentResolver
        for (uri in uris) {
            val name = displayName(ctx, uri)
            if (name == null || !name.endsWith(".csv") || name.contains("_debug")) { notRides++; continue }
            val bytes = try { resolver.openInputStream(uri)?.use { it.readBytes() } } catch (_: Exception) { null }
            if (bytes == null || !String(bytes, 0, minOf(bytes.size, 40)).startsWith("time,elapsed_s")) { notRides++; continue }
            if (exists(ctx, name)) { skipped++; continue }
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "text/csv")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/OpenBikeRide")
            }
            val target = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: continue
            try {
                resolver.openOutputStream(target)?.use { it.write(bytes) }
                copied++
            } catch (_: Exception) {
                resolver.delete(target, null, null)
            }
        }
        // Add the new files to the history used by Progress.
        try { HistoryStore.backfill(ctx) } catch (_: Exception) {}
        return Result(copied, skipped, notRides)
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
