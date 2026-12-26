package io.github.rufid

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

object AppLanguages {
    const val SYSTEM_TAG = ""
    private const val PREFS_NAME = "rufid_language"
    private const val KEY_SELECTED = "selected_language"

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
        val trimmed = raw.trim()
        supported.firstOrNull { it.tag.equals(trimmed, ignoreCase = true) }?.let { return it.tag }
        val locale = Locale.forLanguageTag(trimmed)
        return when (locale.language.lowercase(Locale.ROOT)) {
            "en" -> "en"
            "ru" -> "ru"
            "ko" -> "ko"
            "es" -> "es"
            "zh" -> normalizeChinese(locale)
            else -> SYSTEM_TAG
        }
    }

    private fun normalizeChinese(locale: Locale): String {
        val script = locale.script
        if (script.isNotEmpty() && !script.equals("Hans", ignoreCase = true)) return SYSTEM_TAG
        val country = locale.country
        if (country.equals("TW", ignoreCase = true) ||
            country.equals("HK", ignoreCase = true) ||
            country.equals("MO", ignoreCase = true)
        ) {
            return SYSTEM_TAG
        }
        return "zh-Hans"
    }

    fun selectedTag(context: Context): String {
        if (Build.VERSION.SDK_INT >= 33) {
            val locales = runCatching {
                context.getSystemService(LocaleManager::class.java)?.applicationLocales
            }.getOrNull()
            if (locales == null || locales.isEmpty) return SYSTEM_TAG
            return normalizeTag(locales[0]?.toLanguageTag())
        }
        return storedTag(context)
    }

    fun choices(context: Context): List<Choice> = buildList {
        add(Choice(SYSTEM_TAG, context.getString(R.string.language_system_default)))
        supported.forEach { add(Choice(it.tag, it.nativeName)) }
    }

    fun migrateLegacySelection(context: Context) {
        if (Build.VERSION.SDK_INT < 33) return
        val manager = runCatching {
            context.getSystemService(LocaleManager::class.java)
        }.getOrNull() ?: return
        val prefs = preferences(context)
        if (!prefs.contains(KEY_SELECTED)) return
        val platform = runCatching { manager.applicationLocales }.getOrNull() ?: return
        val editor = prefs.edit()
        if (!platform.isEmpty) {
            editor.remove(KEY_SELECTED).apply()
            return
        }
        val normalized = normalizeTag(prefs.getString(KEY_SELECTED, null))
        if (normalized.isEmpty()) {
            editor.remove(KEY_SELECTED).apply()
            return
        }
        val migrated = runCatching {
            manager.applicationLocales = LocaleList.forLanguageTags(normalized)
        }.isSuccess
        if (migrated) editor.remove(KEY_SELECTED).apply()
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
            val manager = activity.getSystemService(LocaleManager::class.java)
            if (manager != null) {
                manager.applicationLocales =
                    if (normalized.isEmpty()) {
                        LocaleList.getEmptyLocaleList()
                    } else {
                        LocaleList.forLanguageTags(normalized)
                    }
            }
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

    private fun storedTag(context: Context): String =
        normalizeTag(preferences(context).getString(KEY_SELECTED, SYSTEM_TAG))

    private fun preferences(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
