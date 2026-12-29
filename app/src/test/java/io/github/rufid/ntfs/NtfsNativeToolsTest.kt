package io.github.rufid.ntfs

import io.github.rufid.core.OperationCancelledException
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NtfsNativeToolsTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun preparationFailsImmediatelyWhenOnlyMkntfsIsInstalled() {
        val nativeDir = temp.newFolder()
        nativeDir.resolve(NtfsNativeTools.MKNTFS_SO).writeText("test")
        val error = assertThrows(IOException::class.java) {
            NtfsNativeTools.prepareWindowsTools(nativeDir.path, null, temp.newFolder(), arrayOf("x86_64"))
        }
        assertTrue(error.message.orEmpty().contains(NtfsNativeTools.STREAM_SO))
    }

    @Test
    fun preparationExtractsBothToolsAndReusesThemWithoutReopeningApk() {
        val names = listOf(NtfsNativeTools.MKNTFS_SO, NtfsNativeTools.STREAM_SO)
        val apk = temp.newFile("test.apk")
        ZipOutputStream(apk.outputStream()).use { zip ->
            for (name in names) {
                zip.putNextEntry(ZipEntry("lib/x86_64/$name"))
                zip.write(name.toByteArray())
                zip.closeEntry()
            }
        }
        val dir = temp.newFolder()
        val tools = NtfsNativeTools.prepareWindowsTools(null, apk.path, dir, arrayOf("x86_64"))
        assertTrue(apk.delete())
        for (name in names) {
            val file = tools(name)
            assertEquals(dir.resolve(name), file)
            assertEquals(name, file.readText())
            assertTrue(file.canExecute())
            assertSame(file, tools(name))
        }
    }

    @Test
    fun pollingCancellationPreservesOperationCancelledException() {
        val command = if (System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)) {
            listOf(
                "powershell.exe",
                "-NoLogo",
                "-NoProfile",
                "-NonInteractive",
                "-Command",
                "Start-Sleep -Seconds 30",
            )
        } else {
            listOf("sh", "-c", "while :; do :; done")
        }
        var checks = 0

        assertThrows(OperationCancelledException::class.java) {
            RealNtfsProcessLauncher(hostCacheDir = temp.root).run(
                command = command,
                onCancelCheck = {
                    checks++
                    throw OperationCancelledException()
                },
            )
        }

        assertTrue("launcher must poll cancellation while the process is alive", checks > 0)
    }
}
