package io.github.rufid

import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import io.github.rufid.core.CancellationToken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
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
        val manager = app.getSystemService(LocaleManager::class.java)
        if (manager != null) manager.applicationLocales = LocaleList.getEmptyLocaleList()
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
