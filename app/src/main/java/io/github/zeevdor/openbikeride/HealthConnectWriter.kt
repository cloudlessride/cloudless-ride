package io.github.zeevdor.openbikeride

import android.content.Context
import android.content.pm.PackageManager
import android.health.connect.HealthConnectException
import android.health.connect.HealthConnectManager
import android.health.connect.InsertRecordsResponse
import android.health.connect.datatypes.CyclingPedalingCadenceRecord
import android.health.connect.datatypes.CyclingPedalingCadenceRecord.CyclingPedalingCadenceRecordSample
import android.health.connect.datatypes.Device
import android.health.connect.datatypes.Metadata
import android.os.OutcomeReceiver
import java.time.Instant
import java.time.ZoneId

/**
 * Writes cadence into Health Connect using the version built into Android itself
 * (no library). Only cadence is written; the workout and heart rate come from
 * Google Health and the Fitbit Air, so nothing is duplicated. They line up by time.
 */
object HealthConnectWriter {
    const val PERMISSION = "android.permission.health.WRITE_EXERCISE"

    fun hasPermission(ctx: Context) =
        ctx.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun writeCadence(ctx: Context, samples: CadenceSamples, done: (String) -> Unit) {
        if (samples.size < 2) return done("No cadence recorded.")
        val hc = ctx.getSystemService(HealthConnectManager::class.java)
            ?: return done("Health Connect not available.")
        if (!hasPermission(ctx)) return done("No Health Connect permission, cadence kept in the CSV only.")

        try {
            insert(ctx, hc, samples, done)
        } catch (e: Exception) {
            // Never let a Health Connect problem crash the app: the CSV is already saved.
            done("Health Connect error: ${e.message}")
        }
    }

    private fun insert(ctx: Context, hc: HealthConnectManager, samples: CadenceSamples, done: (String) -> Unit) {
        val zone = ZoneId.systemDefault()
        // One record per stretch of riding: split at pauses over 60 s, at a backward
        // clock change (network time correction), and at 10 minutes so each write stays
        // a moderate size.
        val ranges = mutableListOf<IntRange>()
        var from = 0
        for (i in 1..samples.size) {
            val gap = if (i < samples.size) samples.timeAt(i) - samples.timeAt(i - 1) else 0L
            if (i == samples.size || i - from >= 600 || gap > 60_000L || gap < 0L) {
                ranges.add(from until i); from = i
            }
        }
        val records = ranges.filter { !it.isEmpty() }.map { range ->
            val from = range.first
            val to = range.last + 1
            val start = Instant.ofEpochMilli(samples.timeAt(from))
            // End just after the last reading, so neighbouring records never overlap.
            val end = Instant.ofEpochMilli(samples.timeAt(to - 1) + 1)
            val list = (from until to).map {
                CyclingPedalingCadenceRecordSample(samples.rpmAt(it).toDouble(), Instant.ofEpochMilli(samples.timeAt(it)))
            }
            val metadata = Metadata.Builder()
                .setDevice(Device.Builder().setType(Device.DEVICE_TYPE_PHONE).build())
                .setRecordingMethod(Metadata.RECORDING_METHOD_ACTIVELY_RECORDED)
                .build()
            CyclingPedalingCadenceRecord.Builder(metadata, start, end, list)
                .setStartZoneOffset(zone.rules.getOffset(start))
                .setEndZoneOffset(zone.rules.getOffset(end))
                .build()
        }
        hc.insertRecords(records, ctx.mainExecutor,
            object : OutcomeReceiver<InsertRecordsResponse, HealthConnectException> {
                override fun onResult(r: InsertRecordsResponse) =
                    done("Cadence sent to Health Connect (${samples.size} readings).")
                override fun onError(e: HealthConnectException) =
                    done("Health Connect error: ${e.message}")
            })
    }
}

/** Compact storage for one reading per second: two plain number arrays, no objects. */
class CadenceSamples {
    private var times = LongArray(4096)
    private var rpms = IntArray(4096)
    var size = 0; private set

    fun add(timeMs: Long, rpm: Int) {
        if (size == times.size) { times = times.copyOf(size * 2); rpms = rpms.copyOf(size * 2) }
        times[size] = timeMs; rpms[size] = rpm; size++
    }
    fun copy() = CadenceSamples().also { c ->
        c.times = times.copyOf(maxOf(size, 1)); c.rpms = rpms.copyOf(maxOf(size, 1)); c.size = size
    }
    fun clear() { size = 0 }
    fun timeAt(i: Int) = times[i]
    fun rpmAt(i: Int) = rpms[i]
}
