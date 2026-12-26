package io.github.rufid

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import org.w3c.dom.Element

@RunWith(JUnit4::class)
class LocalizedResourcesTest {
    private data class LocaleStrings(
        val locale: String,
        val strings: Map<String, String>,
        val duplicates: List<String>,
    )

    private val localeDirs = linkedMapOf(
        "en" to "values",
        "ko" to "values-ko",
        "ru" to "values-ru",
        "es" to "values-es",
        "zh-Hans" to "values-b+zh+Hans",
    )

    private val placeholderPattern = Regex("%(?:\\d+\\$)?[-#+ 0,(]*\\d*(?:\\.\\d+)?[a-zA-Z%]")

    private fun findResDir(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            for (candidate in listOf(File(dir, "src/main/res"), File(dir, "app/src/main/res"))) {
                if (candidate.isDirectory) return candidate
            }
            dir = dir.parentFile
        }
        error("Could not locate app/src/main/res from ${System.getProperty("user.dir")}")
    }

    private fun loadLocale(resDir: File, locale: String, dirName: String): LocaleStrings {
        val directory = File(resDir, dirName)
        assertTrue("Missing resource directory ${directory.path}", directory.isDirectory)
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setExpandEntityReferences(false)
            isXIncludeAware = false
        }
        val builder = factory.newDocumentBuilder()
        val strings = linkedMapOf<String, String>()
        val duplicates = mutableListOf<String>()
        val files = directory.listFiles { file -> file.isFile && file.name.endsWith(".xml") }
            ?.sortedBy { it.name }
            ?: emptyList()
        for (file in files) {
            val document = builder.parse(file)
            val nodes = document.getElementsByTagName("string")
            for (index in 0 until nodes.length) {
                val element = nodes.item(index) as? Element ?: continue
                val key = element.getAttribute("name")
                if (key.isNullOrEmpty()) continue
                if (element.getAttribute("translatable") == "false") continue
                val value = element.textContent
                if (strings.containsKey(key)) duplicates.add(key)
                strings[key] = value
            }
        }
        return LocaleStrings(locale, strings, duplicates)
    }

    private fun loadAll(): Map<String, LocaleStrings> {
        val resDir = findResDir()
        return localeDirs.mapValues { (locale, dirName) -> loadLocale(resDir, locale, dirName) }
    }

    private fun placeholders(value: String): List<String> =
        placeholderPattern.findAll(value).map { it.value }.sorted().toList()

    @Test
    fun localesHaveMatchingKeysWithoutDuplicatesAndMatchingPlaceholders() {
        val all = loadAll()
        val english = all.getValue("en")
        val failures = mutableListOf<String>()

        for (locale in all.values) {
            for (key in locale.duplicates.distinct().sorted()) {
                failures += "${locale.locale}: duplicate <string name=\"$key\">"
            }
        }
        for (locale in all.values.filter { it.locale != "en" }) {
            val missing = (english.strings.keys - locale.strings.keys).sorted()
            val extra = (locale.strings.keys - english.strings.keys).sorted()
            for (key in missing) failures += "${locale.locale}: missing key $key"
            for (key in extra) failures += "${locale.locale}: extra key $key"
            for (key in english.strings.keys.intersect(locale.strings.keys).sorted()) {
                val expected = placeholders(english.strings.getValue(key))
                val actual = placeholders(locale.strings.getValue(key))
                if (expected != actual) {
                    failures += "${locale.locale}: $key placeholders $actual != English $expected"
                }
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun confirmationKeysKeepStandaloneLatinRInEveryLocale() {
        val all = loadAll()
        val keys = listOf(
            "main_confirm_type_r_hint",
            "main_reinit_type_r_to_continue",
            "ctr_format_panel_hint",
            "ctr_confirm_type_r",
            "ctr_format_confirm_message",
            "ctr_status_format_cancelled_r",
        )
        val standaloneR = Regex("(?<![a-zA-Z])R(?![a-zA-Z])")
        val failures = mutableListOf<String>()
        for (locale in all.values) {
            for (key in keys) {
                val value = locale.strings[key]
                if (value == null) {
                    failures += "${locale.locale}: missing confirmation key $key"
                } else if (!standaloneR.containsMatchIn(value)) {
                    failures += "${locale.locale}: $key lacks standalone Latin R: $value"
                }
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun protectedLiteralsFromEnglishRemainInEveryLocale() {
        val all = loadAll()
        val english = all.getValue("en").strings
        val protected = listOf(
            "Rufid",
            "Ventoid",
            "Ventoy",
            "FreeDOS",
            "Android",
            "Windows",
            "UEFI:NTFS",
            "SHA-256",
            ".iso",
            ".img.gz",
        )
        val failures = mutableListOf<String>()
        for (literal in protected) {
            val keys = english.filterValues { it.contains(literal) }.keys.sorted()
            for (locale in all.values) {
                for (key in keys) {
                    val value = locale.strings[key]
                    if (value == null) {
                        failures += "${locale.locale}: $key missing (English contains $literal)"
                    } else if (!value.contains(literal)) {
                        failures += "${locale.locale}: $key lost $literal: $value"
                    }
                }
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}
