package io.github.rufid

import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.Spinner
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [27, 30, 33, 34, 36])
class UsbActivityTest {
    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) {
            for (index in 0 until childCount) yieldAll(getChildAt(index).descendants())
        }
    }

    @Test fun launchAndRejectWriteWithoutDevice() {
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            val views = activity.window.decorView.descendants()
            val text = views.filterIsInstance<TextView>()
            assertTrue(text.any { it.text.toString() == "No USB mass-storage device found." })
            val picker = views.filterIsInstance<Spinner>().singleOrNull { it.contentDescription == "RAW USB transfer mode" }
            if (Build.VERSION.SDK_INT >= 28) {
                assertNotNull(picker)
                assertEquals(0, picker!!.selectedItemPosition)
                assertEquals(listOf("Adaptive", "Peak 256 KiB", "Peak 1 MiB",
                            "1 MiB USB · 8 MiB reads", "256 KiB USB · 8 MiB reads",
                            "1 MiB USB · 8 MiB writes", "256 KiB USB · 8 MiB writes",
                            "Direct · 8 MiB writes · 24 MiB reads"),
                    (0 until picker.count).map { picker.getItemAtPosition(it).toString() })
                val verify = views.filterIsInstance<android.widget.CheckBox>().single {
                    it.text.toString().contains("Verify again against the source")
                }
                assertTrue(verify.isChecked)
                verify.performClick()
                assertFalse(verify.isChecked)
                for (mode in 3..7) {
                    picker.setSelection(mode, false)
                    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                    assertEquals(View.GONE, verify.visibility)
                    val disclosure = text.single { it.text.contains("Both checks are on.") }.text.toString()
                    assertEquals(mode >= 5, disclosure.contains("Up to 8 MiB await verification at once."))
                    assertTrue(disclosure.contains("spare drive"))
                    assertEquals(mode == 7, disclosure.contains("24 MiB"))
                    if (mode == 7) {
                        assertTrue(disclosure.contains("uncompressed RAW"))
                        assertTrue(disclosure.contains("READ CHECK"))
                    }
                }
                picker.setSelection(0, false)
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                assertEquals(View.VISIBLE, verify.visibility)
                assertFalse(verify.isChecked)
                text.first { it.text.toString() == "WIN FAT32" }.performClick()
                assertFalse(picker.isShown)
                text.first { it.text.toString() == "RAW / DD" }.performClick()
                assertTrue(picker.isShown)
            } else assertNull(picker)
            text.first { it.text.toString() == "READ CHECK" && it.isShown }.performClick()
            assertTrue(text.any { it.text.toString() == "Select a USB device first." })
            text.first { it.text.toString() == "START" && it.isShown }.performClick()
            assertTrue(text.any { it.text.toString().contains("Select both an image") })
        }
    }
}
