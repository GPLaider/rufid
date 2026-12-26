package io.github.rufid

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.LocaleList
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import io.github.rufid.core.CancellationToken
import io.github.rufid.storage.AndroidUriImageSource
import io.github.rufid.windows.WindowsCustomizationOptions
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import org.xmlpull.v1.XmlPullParser

private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"

private fun localeConfigTags(context: Context): List<String> {
    val parser = context.resources.getXml(R.xml.locales_config)
    val tags = mutableListOf<String>()
    try {
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name == "locale") {
                val name = parser.getAttributeValue(ANDROID_NS, "name")
                if (!name.isNullOrBlank()) tags.add(name)
            }
            event = parser.next()
        }
    } finally {
        parser.close()
    }
    return tags
}

private fun View.descendants(): Sequence<View> = sequence {
    yield(this@descendants)
    if (this@descendants is ViewGroup) {
        for (index in 0 until childCount) yieldAll(getChildAt(index).descendants())
    }
}

private fun MainActivity.visibleText(): List<String> =
    window.decorView.descendants()
        .filterIsInstance<TextView>()
        .filter { it.isShown }
        .map { it.text.toString() }
        .toList()

private fun MainActivity.languageButton(): Button =
    window.decorView.descendants()
        .filterIsInstance<Button>()
        .first { it.contentDescription == getString(R.string.language_button) }

private fun MainActivity.privateField(name: String): Any? {
    val field = MainActivity::class.java.getDeclaredField(name)
    field.isAccessible = true
    return field.get(this)
}

private fun MainActivity.setPrivateField(name: String, value: Any?) {
    val field = MainActivity::class.java.getDeclaredField(name)
    field.isAccessible = true
    field.set(this, value)
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], qualifiers = "en")
class AppLanguagesTest {
    private val prefs by lazy {
        RuntimeEnvironment.getApplication()
            .getSharedPreferences("rufid_language", Context.MODE_PRIVATE)
    }

    @Before
    fun clearSelection() {
        prefs.edit().clear().commit()
    }

    @Test
    fun normalizeTagRejectsUnsupportedTags() {
        assertEquals("", AppLanguages.normalizeTag(null))
        assertEquals("", AppLanguages.normalizeTag("fr"))
        assertEquals("", AppLanguages.normalizeTag("zh-TW"))
        assertEquals("", AppLanguages.normalizeTag("zh-Hant"))
        assertEquals("", AppLanguages.normalizeTag("zh-HK"))
        assertEquals("", AppLanguages.normalizeTag("zh-MO"))
        assertEquals("ko", AppLanguages.normalizeTag("KO"))
        assertEquals("zh-Hans", AppLanguages.normalizeTag("zh-hans"))
    }

    @Test
    fun normalizeTagHandlesRegionTags() {
        assertEquals("en", AppLanguages.normalizeTag("en-US"))
        assertEquals("es", AppLanguages.normalizeTag("es-ES"))
        assertEquals("ru", AppLanguages.normalizeTag("ru-RU"))
        assertEquals("ko", AppLanguages.normalizeTag("ko-KR"))
        assertEquals("zh-Hans", AppLanguages.normalizeTag("zh-CN"))
        assertEquals("zh-Hans", AppLanguages.normalizeTag("zh-SG"))
        assertEquals("zh-Hans", AppLanguages.normalizeTag("zh-Hans-CN"))
        assertEquals("", AppLanguages.normalizeTag("zh-Hant-CN"))
        assertEquals("", AppLanguages.normalizeTag("zh-Hans-TW"))
    }

    @Test
    @Config(sdk = [30], qualifiers = "fr")
    fun unsupportedSystemLocaleFallsBackToEnglish() {
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            assertEquals("", AppLanguages.selectedTag(activity))
            assertTrue(activity.visibleText().contains("WRITE"))
            assertEquals("Language", activity.languageButton().text.toString())
        }
    }

    @Test
    @Config(sdk = [30], qualifiers = "en")
    fun unsupportedStoredTagFallsBackToEnglish() {
        prefs.edit().putString("selected_language", "pt-BR").commit()
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            assertEquals("", AppLanguages.selectedTag(activity))
            assertTrue(activity.visibleText().contains("WRITE"))
        }
    }

    @Test
    @Config(sdk = [30], qualifiers = "en")
    fun pre33SelectionAndResetApplyWhenRecreated() {
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val initial = controller.get()
            assertTrue(initial.visibleText().contains("WRITE"))
            assertEquals("", AppLanguages.selectedTag(initial))

            AppLanguages.saveSelection(initial, "ko")
            assertEquals("ko", AppLanguages.selectedTag(initial))
            controller.recreate()
            val korean = controller.get()
            assertTrue(korean.visibleText().contains("쓰기"))
            assertEquals("언어", korean.languageButton().text.toString())

            AppLanguages.saveSelection(korean, "")
            assertEquals("", AppLanguages.selectedTag(korean))
            controller.recreate()
            val reset = controller.get()
            assertTrue(reset.visibleText().contains("WRITE"))
            assertEquals("Language", reset.languageButton().text.toString())
        }
    }

    @Test
    @Config(sdk = [30], qualifiers = "en")
    fun preparedWriteInputsSurviveRecreation() {
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            val image = AndroidUriImageSource(
                uri = Uri.parse("content://example/install.iso"),
                name = "install.iso",
                size = 4096L,
            )
            val customizations = WindowsCustomizationOptions(
                bypassHardwareRequirements = true,
                bypassOnlineAccount = true,
                disableBitLocker = true,
                skipPrivacyQuestions = true,
            )
            activity.setPrivateField("selectedImage", image)
            activity.setPrivateField("windowsCustomizations", customizations)
            activity.setPrivateField("autoVerifyAfterWrite", false)
            (activity.privateField("urlInput") as EditText).setText("https://example.test/os.iso")
            (activity.privateField("checksumInput") as EditText).setText("abc123")
            (activity.privateField("windowsFat32ModeButton") as Button).performClick()
            (activity.privateField("urlModeButton") as Button).performClick()
            val rawPicker = activity.privateField("rawPicker") as Spinner?
            assertNotNull(rawPicker)
            rawPicker!!.setSelection(4, false)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            (activity.privateField("tabFormatButton") as Button).performClick()

            controller.recreate()
            val restored = controller.get()

            assertEquals(image, restored.privateField("selectedImage"))
            assertEquals(
                "https://example.test/os.iso",
                (restored.privateField("urlInput") as EditText).text.toString(),
            )
            assertEquals("abc123", (restored.privateField("checksumInput") as EditText).text.toString())
            assertEquals("Url", (restored.privateField("bootMode") as Enum<*>).name)
            assertEquals("WindowsFat32", (restored.privateField("imageWriteMode") as Enum<*>).name)
            assertEquals(customizations, restored.privateField("windowsCustomizations"))
            assertFalse(restored.privateField("autoVerifyAfterWrite") as Boolean)
            assertEquals("Format", (restored.privateField("activeTab") as Enum<*>).name)
            assertEquals(4, (restored.privateField("rawPicker") as Spinner).selectedItemPosition)
            assertEquals(
                "https://example.test/os.iso",
                (restored.privateField("imageText") as TextView).text.toString(),
            )
            assertEquals(View.VISIBLE, (restored.privateField("formatTabView") as View).visibility)
            assertEquals(View.GONE, (restored.privateField("writeTabContainer") as View).visibility)
            val windowsChecks = (restored.privateField("windowsOptionsContainer") as ViewGroup)
                .descendants().filterIsInstance<CheckBox>().toList()
            assertTrue(windowsChecks.isNotEmpty())
            assertTrue(windowsChecks.all { it.isChecked })
            val verifyBox = restored.window.decorView.descendants().filterIsInstance<CheckBox>()
                .first { it.text.toString() == restored.getString(R.string.main_verify_again_after_write) }
            assertFalse(verifyBox.isChecked)
            assertEquals(View.GONE, verifyBox.visibility)
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "en")
    fun externalLocaleChangeDuringOperationDefersRefreshWithoutCancelling() {
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            val opField = MainActivity::class.java.getDeclaredField("currentOperation").apply {
                isAccessible = true
            }
            val token = CancellationToken.active()
            opField.set(activity, token)
            activity.showBackupStatus("operation running")
            val status = activity.privateField("statusText") as TextView
            val generation = activity.privateField("usbGeneration") as Int

            val rotation = Configuration(activity.resources.configuration).apply {
                orientation = Configuration.ORIENTATION_LANDSCAPE
            }
            activity.onConfigurationChanged(rotation)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertFalse(activity.privateField("pendingLocaleRefresh") as Boolean)

            val localeChange = Configuration(activity.resources.configuration).apply {
                setLocale(Locale.KOREAN)
            }
            activity.onConfigurationChanged(localeChange)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertSame(token, opField.get(activity))
            assertFalse(token.isCancelled)
            assertEquals(generation, activity.privateField("usbGeneration"))
            assertEquals("operation running", status.text.toString())
            assertTrue(activity.privateField("pendingLocaleRefresh") as Boolean)
            assertSame(activity, controller.get())
            token.cancel()
        }
    }

    @Test
    @Config(sdk = [30], qualifiers = "en")
    fun languageDialogListsChoicesAndBlocksDuringOperation() {
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            val button = activity.languageButton()
            assertEquals("Language", button.text.toString())
            assertTrue(button.minHeight >= (48 * activity.resources.displayMetrics.density).toInt())

            button.performClick()
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertNotNull(dialog)
            assertTrue(dialog.isShowing)
            val adapter = dialog.listView.adapter
            assertEquals(
                listOf("System default", "English", "Русский", "한국어", "简体中文", "Español"),
                (0 until adapter.count).map { adapter.getItem(it).toString() },
            )
            assertEquals(0, dialog.listView.checkedItemPosition)
            dialog.dismiss()
            assertFalse(dialog.isShowing)

            val field = MainActivity::class.java.getDeclaredField("currentOperation")
            field.isAccessible = true
            val token = CancellationToken.active()
            field.set(activity, token)
            button.performClick()
            assertFalse(dialog.isShowing)
            assertTrue(
                activity.visibleText().contains(
                    "Finish or cancel the current operation before changing the language.",
                ),
            )
            token.cancel()
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33, 34])
class AppLanguagesApi33Test {
    @Before
    fun clearSystemSelection() {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("rufid_language", Context.MODE_PRIVATE).edit().clear().commit()
        val manager = app.getSystemService(LocaleManager::class.java)
        if (manager != null) manager.applicationLocales = LocaleList.getEmptyLocaleList()
    }

    @Test
    fun legacySelectionMigratesOnceAndPlatformChoiceWins() {
        val app = RuntimeEnvironment.getApplication()
        val manager = app.getSystemService(LocaleManager::class.java)
        assertNotNull(manager)
        val prefs = app.getSharedPreferences("rufid_language", Context.MODE_PRIVATE)

        prefs.edit().putString("selected_language", "ko").commit()
        AppLanguages.migrateLegacySelection(app)
        assertEquals("ko", manager!!.applicationLocales[0]?.toLanguageTag())
        assertFalse(prefs.contains("selected_language"))

        manager.applicationLocales = LocaleList.getEmptyLocaleList()
        AppLanguages.migrateLegacySelection(app)
        assertTrue(manager.applicationLocales.isEmpty)
        assertFalse(prefs.contains("selected_language"))

        prefs.edit().putString("selected_language", "ru").commit()
        manager.applicationLocales = LocaleList.forLanguageTags("fr")
        AppLanguages.migrateLegacySelection(app)
        assertEquals("fr", manager.applicationLocales[0]?.toLanguageTag())
        assertFalse(prefs.contains("selected_language"))
    }

    @Test
    fun api33SelectionUsesLocaleManagerAndResetsToSystem() {
        Robolectric.buildActivity(MainActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            val manager = activity.getSystemService(LocaleManager::class.java)
            assertNotNull(manager)
            assertTrue(Build.VERSION.SDK_INT >= 33)
            assertEquals("", AppLanguages.selectedTag(activity))

            manager!!.applicationLocales = LocaleList.forLanguageTags("fr")
            assertEquals("", AppLanguages.selectedTag(activity))

            manager.applicationLocales = LocaleList.forLanguageTags("zh-CN")
            assertEquals("zh-Hans", AppLanguages.selectedTag(activity))

            manager.applicationLocales = LocaleList.forLanguageTags("zh-TW")
            assertEquals("", AppLanguages.selectedTag(activity))

            AppLanguages.applySelection(activity, "ru")
            assertEquals("ru", manager.applicationLocales[0]?.toLanguageTag())
            assertEquals("ru", AppLanguages.selectedTag(activity))

            AppLanguages.applySelection(activity, "")
            assertTrue(manager.applicationLocales.isEmpty)
            assertEquals("", AppLanguages.selectedTag(activity))
        }
    }

    @Test
    fun choicesMatchSupportedTagsAndLocaleConfig() {
        val app = RuntimeEnvironment.getApplication()
        val choices = AppLanguages.choices(app)
        assertEquals(listOf("", "en", "ru", "ko", "zh-Hans", "es"), choices.map { it.tag })
        assertEquals(
            listOf("System default", "English", "Русский", "한국어", "简体中文", "Español"),
            choices.map { it.label },
        )
        assertEquals(AppLanguages.supportedTags, localeConfigTags(app))
    }
}
