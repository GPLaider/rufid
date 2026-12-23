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

    fun overall(now: Long): String {
        val duration = (now - started).coerceAtLeast(elapsed).coerceAtLeast(1L)
        return String.format(Locale.US, "Total %.2f s · %.2f MiB/s including both passes",
            duration / 1.0e9, bytes * 1.0e9 / duration / 1048576.0)
    }

    fun summary(): String = if (bytes == 0L) "0 bytes confirmed" else
        String.format(Locale.US, "%.2f MiB/s · %.2f s · %d bytes", bytes * 1.0e9 / elapsed / 1048576.0,
            elapsed / 1.0e9, bytes)
}
