package fi.voima.thor.core

import android.content.Context
import android.icu.text.PluralRules
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.w3c.dom.Element

/**
 * What every language's texts have to keep to, read from the text files themselves: Android hides a missing plural form
 * by showing another one. A new language is checked without a line here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LanguagesTest {
    private val placeholder = Regex("""%\d+\$[a-z]|%[a-z]""")

    /** One language's folder: its texts by name, and by name the forms of the ones that count something. */
    private class Texts(val folder: String, val strings: Map<String, String>, val plurals: Map<String, Map<String, String>>) {
        val locale: Locale = when (val name = folder.removePrefix("values").removePrefix("-")) {
            "" -> Locale.ENGLISH
            else -> Locale.forLanguageTag(name.removePrefix("b+").replace('+', '-').replace("-r", "-"))
        }
        val all = strings + plurals.flatMap { (name, forms) -> forms.map { (form, text) -> "$name, $form" to text } }
    }

    private fun Element.children(tag: String) = getElementsByTagName(tag).let { l -> (0 until l.length).map { l.item(it) as Element } }

    private val languages = File("src/main/res").listFiles { f -> File(f, "strings.xml").exists() }!!.sorted().map { folder ->
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(folder, "strings.xml")).documentElement
        Texts(
            folder.name,
            root.children("string").associate { it.getAttribute("name") to it.textContent },
            root.children("plurals").associate { p -> p.getAttribute("name") to p.children("item").associate { it.getAttribute("quantity") to it.textContent } },
        )
    }
    private val english = languages.single { it.folder == "values" }
    private val app: Context get() = ApplicationProvider.getApplicationContext()

    @After fun followSystem() = AppLanguage.pick(app, AppLanguage.SYSTEM)

    @Test fun everyLanguageInThePickerHasItsTexts() {
        assertEquals(
            AppLanguage.entries.filter { it != AppLanguage.SYSTEM }.toSet(),
            languages.map { AppLanguage.of(it.locale.toLanguageTag()) }.toSet(),
        )
        assertEquals("one folder for each", AppLanguage.entries.size - 1, languages.size)
    }

    /** A placeholder lost in translation hides a number, and one too many crashes. */
    @Test fun everyLanguageFillsInTheSame() {
        fun places(text: String) = placeholder.findAll(text).map { it.value }.toSortedSet()
        val wrong = languages.flatMap { l ->
            l.strings.filter { (name, text) -> places(text) != english.strings[name]?.let(::places) }.map { "${l.folder}: ${it.key}" } +
                l.plurals.flatMap { (name, forms) ->
                    val own = english.plurals[name]?.get("other")?.let(::places)
                    forms.filter { places(it.value) != own }.map { "${l.folder}: $name, ${it.key}" }
                }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    /** "1 плитка, 2 плитки, 5 плиток": every form the language uses for the numbers the app can show. */
    @Test fun everyLanguageHasAllItsPluralForms() {
        val wrong = languages.flatMap { l ->
            val rules = PluralRules.forLocale(l.locale)
            val needed = (0..1000).map { rules.select(it.toDouble()) }.toSet() + "other"
            english.plurals.keys.filter { l.plurals[it]?.keys != needed }.map { "${l.folder}: $it needs $needed" }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    /** One text for every number is right in English at best: Russian has three forms. */
    @Test fun whatCountsHasPluralForms() {
        val counts = Regex("""%\d\$[sd] (apps?|background|buttons?|days|games?|more|pages?|profiles?|setups?|sleeps?|tiles? on|times)\b|^1 (app|game|page|saved)\b""")
        // x_buttons is a layout name ("Xbox buttons"), not a count.
        assertEquals(emptyList<String>(), english.strings.filter { counts.containsMatchIn(it.value) && it.key != "x_buttons" }.keys.toList())
    }

    /** A text with a space at its end is stuck to another one, in an order that suits English only. */
    @Test fun everyTextStandsOnItsOwn() {
        val wrong = languages.flatMap { l ->
            l.all.filter { (_, text) -> text.trim('"').let { it != it.trim() || it.take(1) in listOf(",", ".", "，", "。") } }.map { "${l.folder}: ${it.key}" }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test fun everyLanguageIsKept() = AppLanguage.entries.forEach {
        AppLanguage.pick(app, it)
        assertEquals(it, AppLanguage.picked(app))
    }

    /** Android never shows Simplified Chinese texts to a player who reads Traditional Chinese. */
    @Test fun traditionalChineseIsNotSimplified() {
        listOf("zh", "zh-CN", "zh-SG", "zh-Hans", "zh-Hans-CN", "zh-Hans-HK").forEach { assertEquals(it, AppLanguage.CHINESE, AppLanguage.of(it)) }
        listOf("zh-TW", "zh-HK", "zh-MO", "zh-Hant", "zh-Hant-TW", "zh-TW,en").forEach { assertNotEquals(it, AppLanguage.CHINESE, AppLanguage.of(it)) }
    }
}
