package io.github.rufid

import android.annotation.TargetApi
import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale
import org.xmlpull.v1.XmlPullParser

object AppLanguages {
    const val SYSTEM_TAG = ""
    private const val PREFS_NAME = "rufid_language"
    private const val KEY_SELECTED = "selected_language"
    private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"

    data class AppLanguage(val tag: String, val nativeName: String)

    data class Choice(val tag: String, val label: String)

    val supported = listOf(
        AppLanguage("en", "English"),
        AppLanguage("ru", "Русский"),
        AppLanguage("ko", "한국어"),
        AppLanguage("zh-Hans", "简体中文"),
        AppLanguage("es", "Español"),
    )

    val supportedTags: List<String>
        get() = supported.map { it.tag }

    fun normalizeTag(raw: String?): String {
        if (raw.isNullOrBlank()) return SYSTEM_TAG
        return supported.firstOrNull { it.tag.equals(raw.trim(), ignoreCase = true) }?.tag ?: SYSTEM_TAG
    }

    fun selectedTag(context: Context): String =
        if (Build.VERSION.SDK_INT >= 33) applicationLocaleTag(context) else storedTag(context)

    fun choices(context: Context): List<Choice> = buildList {
        add(Choice(SYSTEM_TAG, context.getString(R.string.language_system_default)))
        supported.forEach { add(Choice(it.tag, it.nativeName)) }
    }

    fun localeConfigTags(context: Context): List<String> {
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

    fun saveSelection(context: Context, tag: String) {
        val normalized = normalizeTag(tag)
        val editor = preferences(context).edit()
        if (normalized.isEmpty()) editor.remove(KEY_SELECTED) else editor.putString(KEY_SELECTED, normalized)
        editor.apply()
    }

    fun applySelection(activity: Activity, tag: String) {
        val normalized = normalizeTag(tag)
        if (Build.VERSION.SDK_INT >= 33) {
            applyToLocaleManager(activity, normalized)
        } else {
            saveSelection(activity, normalized)
            if (!activity.isFinishing) activity.recreate()
        }
    }

    fun wrapContext(base: Context): Context {
        if (Build.VERSION.SDK_INT >= 33) return base
        val tag = storedTag(base)
        if (tag.isEmpty()) return base
        val locale = Locale.forLanguageTag(tag)
        val configuration = Configuration(base.resources.configuration)
        configuration.setLocale(locale)
        configuration.setLayoutDirection(locale)
        return base.createConfigurationContext(configuration)
    }

    @TargetApi(33)
    private fun applyToLocaleManager(context: Context, tag: String) {
        val manager = context.getSystemService(LocaleManager::class.java) ?: return
        manager.applicationLocales =
            if (tag.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
    }

    @TargetApi(33)
    private fun applicationLocaleTag(context: Context): String {
        val locales = runCatching {
            context.getSystemService(LocaleManager::class.java)?.applicationLocales
        }.getOrNull()
        if (locales == null || locales.isEmpty) return SYSTEM_TAG
        return normalizeTag(locales[0]?.toLanguageTag())
    }

    private fun storedTag(context: Context): String =
        normalizeTag(preferences(context).getString(KEY_SELECTED, SYSTEM_TAG))

    private fun preferences(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
