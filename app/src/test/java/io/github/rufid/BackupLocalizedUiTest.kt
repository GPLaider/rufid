package io.github.rufid

import android.content.res.Configuration
import java.util.Locale
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ko")
class BackupLocalizedUiTest {
    @Test
    fun koreanIsoOptionLabelUsesLocalizedTermsAndDiffersFromEnglish() {
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            val label = activity.backupFormatLabels()[2]
            assertTrue(label.contains("ISO"))
            assertTrue(label.contains(".iso"))
            assertTrue(label.contains("볼륨") || label.contains("추출"))
            val englishConfig = Configuration(activity.resources.configuration).apply {
                setLocale(Locale.ENGLISH)
            }
            val english = activity.createConfigurationContext(englishConfig)
                .getString(R.string.backup_format_iso)
            assertNotEquals(english, label)
        }
    }
}
