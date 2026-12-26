package io.github.rufid

import android.app.Activity
import android.content.DialogInterface
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupUiTest {
    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) {
            for (index in 0 until childCount) yieldAll(getChildAt(index).descendants())
        }
    }

    private fun MainActivity.statusTexts(): List<String> =
        window.decorView.descendants().filterIsInstance<TextView>().map { it.text.toString() }.toList()

    private fun MainActivity.dispatchBackupResult(resultCode: Int, data: android.content.Intent?) {
        MainActivity::class.java.getDeclaredMethod(
            "onActivityResult",
            Int::class.javaPrimitiveType!!,
            Int::class.javaPrimitiveType!!,
            android.content.Intent::class.java,
        ).apply { isAccessible = true }.invoke(this, 11, resultCode, data)
    }

    @Test
    fun backupFormatChoicesAddCompactIsoOption() {
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            assertEquals(
                listOf(
                    "Raw image (.img)",
                    "Compressed gzip image (.img.gz)",
                    "Extract ISO volume (.iso)",
                ),
                activity.backupFormatLabels().toList(),
            )
            assertEquals(BackupFormat.Raw, activity.backupFormatForChoice(0))
            assertEquals(BackupFormat.Gzip, activity.backupFormatForChoice(1))
            assertEquals(BackupFormat.IsoVolume, activity.backupFormatForChoice(2))
            assertTrue(
                activity.backupFormatLabels().toList()
                    .contains(activity.getString(R.string.backup_format_iso)),
            )
        }
    }

    @Test
    fun cancelledBackupPickerShowsSafeStatus() {
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            activity.dispatchBackupResult(Activity.RESULT_CANCELED, null)
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertTrue(
                activity.statusTexts()
                    .contains(activity.getString(R.string.backup_status_cancelled_clean)),
            )
            assertNull(Shadows.shadowOf(activity).nextStartedActivity)
        }
    }

    @Test
    fun cancelledIsoConfirmationShowsCancelledStatus() {
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            val size = "80 KiB (81920 B)"
            val ready = activity.getString(R.string.backup_status_iso_ready, "USB drive", size)
            val cancelled = activity.getString(R.string.backup_status_cancelled_clean)

            activity.showBackupStatus(ready)
            activity.showIsoExportConfirmationDialog("USB drive", size, "rufid-usb-volume.iso") {}
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue(activity.statusTexts().contains(cancelled))

            activity.showBackupStatus(ready)
            activity.showIsoExportConfirmationDialog("USB drive", size, "rufid-usb-volume.iso") {}
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            ShadowAlertDialog.getLatestAlertDialog().cancel()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue(activity.statusTexts().contains(cancelled))
        }
    }

    @Test
    fun recreatedBackupPickerResultExpiresWithoutWriting() {
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            activity.dispatchBackupResult(
                Activity.RESULT_OK,
                android.content.Intent().setData(android.net.Uri.parse("content://example/backup")),
            )
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertTrue(
                activity.statusTexts()
                    .contains(activity.getString(R.string.backup_status_picker_expired)),
            )
            assertNull(Shadows.shadowOf(activity).nextStartedActivity)
        }
    }
}
