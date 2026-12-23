package io.github.rufid

import io.github.rufid.usb.UsbTarget
import io.github.rufid.usb.selectTarget
import io.github.gplaider.libusboid.WriteUncertainException
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class UsbResultTest {
    @Test fun ambiguousOrRemovedDeviceRequiresSelection() {
        val a = UsbTarget("a", 1, 2, 0, 0, 129, 2)
        val b = a.copy(path = "b")
        val alt = a.copy(alternate = 1)
        assertEquals(a, selectTarget(listOf(a), null))
        assertNull(selectTarget(listOf(a, b), null))
        assertEquals(a, selectTarget(listOf(b, a), a))
        assertNull(selectTarget(listOf(b), a))
        assertNull(selectTarget(listOf(a, alt), null))
        assertEquals(alt, selectTarget(listOf(a, alt), alt))
        assertNull(selectTarget(listOf(a, a), a))
        assertNull(selectTarget(emptyList(), a))
    }

    @Test fun distinguishesTheFaultedRangeFromTheExactMismatch() {
        val mismatch = io.github.gplaider.libusboid.ReadbackMismatchException(8199L, 16L)
        val write = io.github.gplaider.libusboid.WriteUncertainException(4096L, 8L, 32, mismatch)
        assertEquals("Mismatch at byte 8199 · LBA 16", UsbReports.failure(mismatch))
        assertEquals("Uncertain write · LBA 8 · 32 blocks · Mismatch at byte 8199 · LBA 16", UsbReports.failure(write))
    }

    @Test fun inconclusiveHighAddressAndChangedLowSectorHaveDifferentReports() {
        val high = 1L shl 32
        val before = io.github.gplaider.libusboid.IndistinguishableAddressException(high)
        val changed = io.github.gplaider.libusboid.UnexpectedSectorChangeException(8201, 16)
        val after = WriteUncertainException(high * 512, high, 16384, changed)
        assertEquals(
            "Stopped before the batch containing LBA 4294967296 · Low and high addresses indistinguishable",
            UsbReports.failure(before),
        )
        assertEquals(
            "Uncertain write · LBA 4294967296 · 16384 blocks · Sector outside batch changed · LBA 16 · byte 8201",
            UsbReports.failure(after),
        )
    }

    @Test fun rateUsesConfirmedBytesAndMonotonicTimeOnly() {
        val rate = VerifiedRate(8300000000L)
        assertEquals("0 bytes confirmed", rate.summary())
        rate.update(2097152, 8550000000L)
        assertEquals("8.00 MiB/s · 0.25 s · 2097152 bytes", rate.summary())
        rate.update(4194304, 9300000000L)
        assertEquals("4.00 MiB/s · 1.00 s · 4194304 bytes", rate.summary())
        assertEquals("Total 2.00 s · 2.00 MiB/s including both passes", rate.overall(10300000000L))
        assertEquals("4.00 MiB/s · 1.00 s · 4194304 bytes", rate.summary())
        assertThrows(IllegalArgumentException::class.java) { rate.update(1L, 9500000000L) }
    }

    @Test fun resultDoesNotCopyExceptionMessagesOrFileNames() {
        val error = WriteUncertainException(5120L, 10L, 4096, IOException("/Private/volume/image.img"))
        assertEquals("Uncertain write · LBA 10 · 4096 blocks · IOException", UsbReports.failure(error))
        assertEquals("Failed · IOException", UsbReports.failure(error.cause!!))
    }
}
