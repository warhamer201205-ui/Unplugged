package com.h_ide4pda.unplugged

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

class LocalizationTest {
    private class Res(val strings: Map<String, String>, val plurals: Map<String, Map<String, String>>)

    private fun load(dir: String): Res {
        val file = listOf("src/main/res", "app/src/main/res").map { File(it, "$dir/strings.xml") }.first { it.exists() }
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val strings = LinkedHashMap<String, String>()
        val plurals = LinkedHashMap<String, Map<String, String>>()
        val nodes = doc.documentElement.childNodes
        for (i in 0 until nodes.length) {
            val e = nodes.item(i) as? Element ?: continue
            when (e.tagName) {
                "string" -> strings[e.getAttribute("name")] = e.textContent
                "plurals" -> {
                    val items = e.getElementsByTagName("item")
                    plurals[e.getAttribute("name")] =
                        (0 until items.length).associate { (items.item(it) as Element).getAttribute("quantity") to items.item(it).textContent }
                }
            }
        }
        return Res(strings, plurals)
    }

    private val en = load("values")
    private val langs = listOf("ru", "uk", "pl")

    @Test fun everyKeyIsTranslated() {
        for (lang in langs) {
            val r = load("values-$lang")
            assertEquals("$lang strings", emptySet<String>(), en.strings.keys - r.strings.keys)
            assertEquals("$lang extra", emptySet<String>(), r.strings.keys - en.strings.keys)
            assertEquals("$lang plurals", en.plurals.keys, r.plurals.keys)
        }
    }

    private val placeholder = Regex("""%(\d+\$)?[sd]|%%""")

    @Test fun placeholdersMatchEnglish() {
        for (lang in langs) {
            val r = load("values-$lang")
            for ((k, v) in en.strings) {
                fun args(s: String) = placeholder.findAll(s).map { it.value }.filter { it != "%%" }.sorted().toList()
                assertEquals("$lang/$k", args(v), args(r.strings.getValue(k)))
            }
        }
    }

    /** CLDR plural rules of the integer operand. */
    private fun category(lang: String, n: Int): String = when (lang) {
        "ru", "uk" -> when {
            n % 10 == 1 && n % 100 != 11 -> "one"
            n % 10 in 2..4 && n % 100 !in 12..14 -> "few"
            else -> "many"
        }
        "pl" -> when {
            n == 1 -> "one"
            n % 10 in 2..4 && n % 100 !in 12..14 -> "few"
            else -> "many"
        }
        else -> if (n == 1) "one" else "other"
    }

    private fun plural(lang: String, key: String, n: Int): String {
        val items = load(if (lang == "en") "values" else "values-$lang").plurals.getValue(key)
        return items.getValue(category(lang, n)).format(n)
    }

    @Test fun pluralsForSlavicLanguages() {
        val ns = listOf(1, 2, 5, 21, 22, 25)
        assertEquals(listOf("1 раз", "2 раза", "5 раз", "21 раз", "22 раза", "25 раз"), ns.map { plural("ru", "act_times", it) })
        assertEquals(listOf("1 раз", "2 рази", "5 разів", "21 раз", "22 рази", "25 разів"), ns.map { plural("uk", "act_times", it) })
        assertEquals(listOf("1 raz", "2 razy", "5 razy", "21 razy", "22 razy", "25 razy"), ns.map { plural("pl", "act_times", it) })
        for (lang in langs) {
            val items = load("values-$lang").plurals
            for ((k, v) in items) assertTrue("$lang/$k", v.keys.containsAll(listOf("one", "few", "many", "other")))
        }
        assertEquals("по 22 зарядкам", plural("ru", "cap_by_charges", 22))
        assertEquals("на основі 21 заряджання", plural("uk", "cap_by_charges", 21))
        assertEquals("na podstawie 22 ładowań", plural("pl", "cap_by_charges", 22))
    }

    @Test fun hoursMinutesAndMahPerLanguage() {
        fun s(lang: String, key: String) = load(if (lang == "en") "values" else "values-$lang").strings.getValue(key)
        assertEquals("1 ч 15 мин", s("ru", "d_hm").format(1, 15))
        assertEquals("1 год 05 хв", s("uk", "d_hm").format(1, 5))
        assertEquals("1 godz. 15 min", s("pl", "d_hm").format(1, 15))
        assertEquals("1 h 15 min", s("en", "d_hm").format(1, 15))
        assertEquals("<1 хв", s("uk", "d_lt_m"))
        assertEquals("12 мА·ч", s("ru", "mah_value").format("12"))
        assertEquals("12 мА·год", s("uk", "mah_value").format("12"))
        assertEquals("12 mAh", s("pl", "mah_value").format("12"))
        assertEquals("12 mAh", s("en", "mah_value").format("12"))
        // Power is "W" in every language.
        for (lang in listOf("en") + langs) {
            assertTrue(lang, s(lang, "val_w").format("23").endsWith(" W"))
            assertTrue(lang, s(lang, "icon_w").endsWith("W"))
        }
    }

    @Test fun decimalSeparatorFollowsLocale() {
        val old = Locale.getDefault()
        try {
            for ((tag, sep) in listOf("en" to ".", "ru" to ",", "uk" to ",", "pl" to ",")) {
                Locale.setDefault(Locale.forLanguageTag(tag))
                assertEquals(tag, "12${sep}5", num(12.5))
                assertEquals(tag, "<0${sep}1", small(0.01))
            }
        } finally {
            Locale.setDefault(old)
        }
    }
}
