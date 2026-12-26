package io.github.rufid

import android.content.Context
import android.os.Build
import io.github.gplaider.libusboid.ReadbackMismatchException
import io.github.gplaider.libusboid.UnexpectedSectorChangeException
import io.github.gplaider.libusboid.IndistinguishableAddressException
import io.github.gplaider.libusboid.WriteUncertainException
import io.github.rufid.core.OperationCancelledException
import io.github.rufid.usb.UsbMassStorageDevice
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Local summaries deliberately omit file names, USB serials, paths and drive contents. */
internal object UsbReports {
    private const val KEY = "recent"
    private const val DIVIDER = "\n\n"
    private fun prefs(context: Context) = context.getSharedPreferences("usb-runs", Context.MODE_PRIVATE)

    fun history(context: Context): String = prefs(context).getString(KEY, "").orEmpty()

    @Synchronized fun clear(context: Context) = prefs(context).edit().remove(KEY).apply()

    @Synchronized fun save(context: Context, device: UsbMassStorageDevice, report: String): String {
        val date = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())
        val id = String.format(Locale.US, "%04X:%04X", device.device.vendorId, device.device.productId)
        val entry = "$date · ${BuildConfig.VERSION_NAME}\n${Build.MODEL} · API ${Build.VERSION.SDK_INT} · USB $id\n$report"
        val previous = history(context).split(DIVIDER).filter { it.isNotBlank() }.take(5)
        prefs(context).edit().putString(KEY, (listOf(entry) + previous).joinToString(DIVIDER)).apply()
        return entry
    }

    fun failure(error: Throwable): String = when (error) {
        is OperationCancelledException -> "Cancelled"
        is ReadbackMismatchException -> "Mismatch at byte ${error.byteOffset} · LBA ${error.lba}"
        is IndistinguishableAddressException ->
            "Stopped before the batch containing LBA ${error.lba} · Low and high addresses indistinguishable"
        is WriteUncertainException -> {
            val cause = error.cause
            val reason = when (cause) {
                is ReadbackMismatchException -> failure(cause)
                is UnexpectedSectorChangeException -> "Sector outside batch changed · LBA ${cause.lba} · byte ${cause.byteOffset}"
                else -> cause?.javaClass?.simpleName
            }
            "Uncertain write · LBA ${error.lba} · ${error.blocks} blocks · $reason"
        }
        else -> "Failed · ${error.javaClass.simpleName}"
    }
}

internal class VerifiedRate(private val started: Long) {
    var bytes = 0L
        private set
    var elapsed = 0L
        private set

    fun update(confirmed: Long, now: Long) {
        require(confirmed >= bytes)
        bytes = confirmed
        elapsed = (now - started).coerceAtLeast(1L)
    }

    data class Confirmed(val bytes: Long, val elapsedNanos: Long, val mibPerSecond: Double)
    data class Overall(val bytes: Long, val durationNanos: Long, val mibPerSecond: Double)

    fun overallDetails(now: Long): Overall {
        val duration = (now - started).coerceAtLeast(elapsed).coerceAtLeast(1L)
        return Overall(bytes, duration, bytes * 1.0e9 / duration / 1048576.0)
    }

    fun overall(now: Long): String {
        val overall = overallDetails(now)
        return String.format(Locale.US, "Total %.2f s · %.2f MiB/s including both passes",
            overall.durationNanos / 1.0e9, overall.mibPerSecond)
    }

    fun confirmed(): Confirmed? = if (bytes == 0L) null else
        Confirmed(bytes, elapsed, bytes * 1.0e9 / elapsed / 1048576.0)

    fun summary(): String = confirmed()?.let {
        String.format(Locale.US, "%.2f MiB/s · %.2f s · %d bytes",
            it.mibPerSecond, it.elapsedNanos / 1.0e9, it.bytes)
    } ?: "0 bytes confirmed"
}
