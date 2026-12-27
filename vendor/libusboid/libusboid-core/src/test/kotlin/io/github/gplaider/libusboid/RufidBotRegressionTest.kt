package io.github.gplaider.libusboid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class RufidBotRegressionTest {
    @Test
    fun cswResidueParsesAsUnsigned32Bit() {
        // Production uses ByteBuffer.int bits then parseCswResidueUnsigned (not a separate byte parser).
        val highBit = BulkOnlyValidation.parseCswResidueUnsigned(0x8000_0000.toInt())
        assertEquals(0x8000_0000L, highBit)

        val max = BulkOnlyValidation.parseCswResidueUnsigned(-1)
        assertEquals(0xffff_ffffL, max)

        val zero = BulkOnlyValidation.parseCswResidueUnsigned(0)
        assertEquals(0L, zero)

        val small = BulkOnlyValidation.parseCswResidueUnsigned(512)
        assertEquals(512L, small)
    }

    @Test
    fun zeroLengthControlOnlyNegativeFails() {
        assertTrue(BulkOnlyValidation.isZeroLengthControlTransferOk(0))
        assertTrue(BulkOnlyValidation.isZeroLengthControlTransferOk(1))
        assertFalse(BulkOnlyValidation.isZeroLengthControlTransferOk(-1))
        assertFalse(BulkOnlyValidation.isZeroLengthControlTransferOk(-32))
    }

    @Test
    fun zeroLengthControlFailureMessageNamesStepAndIds() {
        val msg = BulkOnlyValidation.zeroLengthControlFailureMessage(
            step = "MASS_STORAGE_RESET",
            result = -1,
            interfaceId = 0,
        )
        assertTrue(msg.contains("step=MASS_STORAGE_RESET"))
        assertTrue(msg.contains("result=-1"))
        assertTrue(msg.contains("interfaceId=0"))

        val halt = BulkOnlyValidation.zeroLengthControlFailureMessage(
            step = "CLEAR_FEATURE(ENDPOINT_HALT)",
            result = -1,
            endpointAddress = 0x81,
        )
        assertTrue(halt.contains("endpointAddress=0x81"))
    }

    @Test
    fun requireZeroLengthControlOkThrowsOnNegative() {
        try {
            requireZeroLengthControlOk(-1, step = "MASS_STORAGE_RESET", interfaceId = 2)
            fail("expected IOException")
        } catch (error: IOException) {
            assertTrue(error.message!!.contains("MASS_STORAGE_RESET"))
            assertTrue(error.message!!.contains("interfaceId=2"))
        }
    }

    @Test
    fun passedStatusWithResidueIsNotSuccessMessage() {
        val msg = BulkOnlyValidation.cswPassedWithUnexpectedResidueMessage(
            commandName = "WRITE(10)",
            status = 0,
            residue = 512L,
            dataLength = 4096,
        )
        assertTrue(msg.contains("WRITE(10)"))
        assertTrue(msg.contains("residue=512"))
        assertTrue(msg.contains("dataLength=4096"))
        assertTrue(msg.contains("status=0"))
    }

    @Test
    fun setInterfacePolicyHardOnlyForNonZeroAlt() {
        assertFalse(BulkOnlyValidation.setInterfaceFailureIsHard(0))
        assertTrue(BulkOnlyValidation.setInterfaceFailureIsHard(1))
    }

    @Test
    fun scsiCommandExceptionResidueIsLongAndInMessage() {
        val ex = ScsiCommandException(
            commandName = "WRITE(10)",
            status = 1,
            residue = 0x8000_0000L,
            sense = null,
        )
        assertEquals(0x8000_0000L, ex.residue)
        assertTrue(ex.message!!.contains("residue=${0x8000_0000L}"))
    }

    @Test
    fun strictDefaultRequiresControlReset() {
        val pipe = FakeUsbStoragePipe().apply { resetControlResult = -1 }
        val disk = ScsiBlockDevice(pipe)
        try {
            disk.init()
            fail("expected IOException")
        } catch (error: IOException) {
            assertTrue(error.message!!.contains("MASS_STORAGE_RESET"))
            assertTrue(error.message!!.contains("result=-1"))
        }
        assertTrue(pipe.controlTransfers.any { it.request == BulkOnlyConstants.MASS_STORAGE_RESET })
        assertTrue(pipe.commands.isEmpty())
        assertTrue(pipe.released)
        assertTrue(pipe.closed)
    }

    @Test
    fun probeFirstSucceedsWithoutWritesOrControlReset() {
        val pipe = FakeUsbStoragePipe().apply { resetControlResult = -1 }
        val disk = ScsiBlockDevice(pipe, ScsiBlockDeviceConfig(probeBeforeReset = true))
        try {
            disk.init()
            assertEquals(524288L, disk.sizeBytes)
        } finally {
            disk.close()
        }
        assertTrue(pipe.controlTransfers.isEmpty())
        assertEquals(
            listOf(Scsi.TEST_UNIT_READY, Scsi.READ_CAPACITY_10),
            pipe.commands.map { it.opcode },
        )
        assertTrue(pipe.outChunkSizes.isEmpty())
        assertEquals(0, pipe.flushCount)
    }

    @Test
    fun probeFirstStillRequiresResetOnNonDefaultAlternate() {
        val pipe = FakeUsbStoragePipe(alternateSetting = 1).apply { resetControlResult = -1 }
        val disk = ScsiBlockDevice(pipe, ScsiBlockDeviceConfig(probeBeforeReset = true))
        try {
            disk.init()
            fail("expected IOException")
        } catch (error: IOException) {
            assertTrue(error.message!!.contains("MASS_STORAGE_RESET"))
        }
        assertTrue(pipe.controlTransfers.any { it.request == BulkOnlyConstants.MASS_STORAGE_RESET })
        assertTrue(pipe.commands.isEmpty())
    }

    @Test
    fun probeFirstTransportFaultFailsClosedWhenResetFails() {
        val pipe = FakeUsbStoragePipe().apply {
            resetControlResult = -1
            bulkOutOverrides.add { _, _, _ -> -1 }
        }
        val disk = ScsiBlockDevice(pipe, ScsiBlockDeviceConfig(probeBeforeReset = true))
        try {
            disk.init()
            fail("expected IOException")
        } catch (error: IOException) {
            assertTrue(error.message!!.contains("CBW transfer failed"))
        }
        assertTrue(pipe.controlTransfers.any { it.request == BulkOnlyConstants.MASS_STORAGE_RESET })
        assertTrue(disk.isFaulted)
        assertTrue(pipe.released)
        assertTrue(pipe.closed)
        try {
            disk.read(ByteArray(512), 0, 512)
            fail("expected IOException")
        } catch (_: IOException) {
        }
    }

    @Test
    fun transientHeaderFailureResetsOncePerRecoverySequence() {
        for (probe in listOf(true, false)) {
            val pipe = FakeUsbStoragePipe()
            val sequence = listOf(
                BulkOnlyConstants.MASS_STORAGE_RESET to pipe.interfaceId,
                BulkOnlyConstants.USB_REQ_CLEAR_FEATURE to pipe.inEndpointAddress,
                BulkOnlyConstants.USB_REQ_CLEAR_FEATURE to pipe.outEndpointAddress,
            )
            pipe.bulkOutOverrides.add { _, _, _ -> -1 }
            ScsiBlockDevice(
                pipe,
                ScsiBlockDeviceConfig(probeBeforeReset = probe, sleeper = Sleeper { }),
            ).use { disk ->
                disk.init()
                assertEquals(524288L, disk.sizeBytes)
            }
            assertEquals(if (probe) sequence else sequence + sequence, pipe.controlTransfers.map { it.request to it.index })
            assertEquals(
                listOf(Scsi.TEST_UNIT_READY, Scsi.READ_CAPACITY_10),
                pipe.commands.map { it.opcode },
            )
            assertTrue(pipe.outChunkSizes.isEmpty())
            assertEquals(0, pipe.flushCount)
        }
    }

    @Test
    fun probeLunLookupPrecedesStrictResetFailure() {
        val fake = FakeUsbStoragePipe().apply { resetControlResult = -1 }
        val requests = mutableListOf<Int>()
        val pipe = object : UsbBulkPipe by fake {
            override fun controlTransfer(
                requestType: Int,
                request: Int,
                value: Int,
                index: Int,
                buffer: ByteArray,
                length: Int,
                timeoutMs: Int,
            ): Int {
                requests.add(request)
                if (request == BulkOnlyConstants.GET_MAX_LUN) {
                    assertTrue(fake.claimed)
                    buffer[0] = 1
                    return 1
                }
                return fake.controlTransfer(requestType, request, value, index, buffer, length, timeoutMs)
            }
        }
        val config = ScsiBlockDeviceConfig(lun = 1, probeBeforeReset = true)
        val error = assertThrows(IOException::class.java) {
            ScsiBlockDevice(pipe, config).init()
        }
        assertEquals(listOf(BulkOnlyConstants.GET_MAX_LUN, BulkOnlyConstants.MASS_STORAGE_RESET), requests)
        assertTrue(error.message!!.contains("MASS_STORAGE_RESET"))
        assertTrue(fake.commands.isEmpty())
        assertTrue(fake.released && fake.closed)
    }

    @Test
    fun probeRejectsInvalidReportedBlockSizeWithoutAcceptingCapacity() {
        val pipe = FakeUsbStoragePipe(reportedBlockSize = 0)
        val disk = ScsiBlockDevice(pipe, ScsiBlockDeviceConfig(probeBeforeReset = true))
        val error = assertThrows(IOException::class.java) {
            disk.init()
        }
        assertTrue(error.message!!.contains("Unsupported SCSI block size: 0"))
        assertEquals(0L, disk.sizeBytes)
        assertEquals(listOf(Scsi.TEST_UNIT_READY, Scsi.READ_CAPACITY_10), pipe.commands.map { it.opcode })
        assertTrue(pipe.controlTransfers.isEmpty())
        assertTrue(pipe.outChunkSizes.isEmpty())
        assertEquals(0, pipe.flushCount)
        assertTrue(pipe.released && pipe.closed)
    }

    @Test
    fun probePersistentNotReadyUsesBoundedRetriesWithoutReset() {
        val pipe = FakeUsbStoragePipe().apply { turFailCount = 3 }
        val delays = mutableListOf<Long>()
        val config = ScsiBlockDeviceConfig(
            probeBeforeReset = true,
            readyMaxAttempts = 3,
            readyRetryDelayMs = 25L,
            sleeper = Sleeper { delays.add(it) },
        )
        val error = assertThrows(IOException::class.java) {
            ScsiBlockDevice(pipe, config).init()
        }
        assertTrue(error.cause is ScsiCommandException)
        val pair = listOf(Scsi.TEST_UNIT_READY, Scsi.REQUEST_SENSE)
        assertEquals(List(3) { pair }.flatten(), pipe.commands.map { it.opcode })
        assertEquals(listOf(25L, 25L), delays)
        assertTrue(pipe.controlTransfers.isEmpty())
        assertTrue(pipe.outChunkSizes.isEmpty())
        assertEquals(0, pipe.flushCount)
        assertTrue(pipe.released && pipe.closed)
    }
}
