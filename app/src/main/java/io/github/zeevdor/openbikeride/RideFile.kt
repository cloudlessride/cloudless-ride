package io.github.zeevdor.openbikeride

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.BufferedWriter
import java.io.IOException
import java.io.OutputStreamWriter

/**
 * The ride is written straight to Downloads/OpenBikeRide as it happens, so nothing is
 * kept in memory and a crash loses at most the last minute. You can also open the
 * files directly with the Files app, no sharing needed.
 */
class RideFile(ctx: Context, name: String, mime: String = "text/csv") {
    val uri: Uri
    private val writer: BufferedWriter

    init {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/OpenBikeRide")
        }
        val resolver = ctx.contentResolver
        uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("Could not create ride file")
        writer = BufferedWriter(OutputStreamWriter(resolver.openOutputStream(uri)!!), 16 * 1024)
    }

    /** False once writing failed (storage full, card removed): the ride carries on without the file. */
    var ok = true; private set

    fun line(s: String) {
        if (!ok) return
        try { writer.write(s); writer.newLine() } catch (e: IOException) { fail(e) }
    }
    fun flush() {
        if (!ok) return
        try { writer.flush() } catch (e: IOException) { fail(e) }
    }
    private fun fail(e: IOException) { ok = false; DebugLog.add("CSV write failed: ${e.message}") }
    fun close() = try { writer.close() } catch (_: Exception) {}
}
