package io.github.rufid.partition

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.rufid.core.BootMediaInspector
import io.github.rufid.core.RawImageWriter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class FreeDosPayloadIntegrationTest {
    @Test
    fun packagedImageWritesAnActiveFat16PartitionWithinTheDeclaredSize() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val path = "payloads/dos/freedos.img"
        val size = context.assets.open("$path.size").bufferedReader().use { it.readText().trim().toLong() }
        assertEquals(32L * 1024L * 1024L, size)
        val output = File.createTempFile("freedos-", ".img", context.cacheDir)
        try {
            FileBlockDevice(output, size + 512).use { disk ->
                val sentinel = ByteArray(512) { 0x5a }
                disk.seek(size)
                disk.write(sentinel, 0, sentinel.size)
                disk.seek(0)
                context.assets.open(path).use { source ->
                    RawImageWriter(disk).write(source, size) {}
                }
                val media = BootMediaInspector(disk).inspect()
                val partition = media.partitions.single()
                assertTrue(media.hasMbrSignature && partition.bootable)
                assertEquals("0x0E", partition.typeHex)
                assertEquals(2048L, partition.startSector)
                assertEquals(size / disk.blockSize, partition.startSector + partition.sectorCount)
                assertEquals(partition.startSector, media.bootSector.lba)
                assertTrue(media.bootSector.hasSignature && media.looksLikeFreeDos)
                assertEquals("FAT16", media.bootSector.fileSystem)

                disk.seek(size)
                val after = ByteArray(sentinel.size)
                assertEquals(after.size, disk.read(after, 0, after.size))
                assertArrayEquals(sentinel, after)
            }
        } finally {
            output.delete()
        }
    }
}
