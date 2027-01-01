package fi.voima.thor.core

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.R
import fi.voima.thor.lights.Presets
import fi.voima.thor.panel.model.PanelTile
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class WordsTest {
    private val app: Context get() = ApplicationProvider.getApplicationContext()
    private val placeholder = Regex("""%\d+\$[a-z]|%[a-z]""")

    @Test fun theListsHaveTheSameLinesInEveryLanguage() = listOf(R.array.sleep_log, R.array.power_problems, R.array.update_problems).forEach { list ->
        fun lines(language: AppLanguage) = app.createConfigurationContext(Configuration(app.resources.configuration).apply { setLocale(Locale.forLanguageTag(language.tag)) })
            .resources.getStringArray(list).map { l -> placeholder.findAll(l).map { it.value }.sorted().toList() }
        val english = lines(AppLanguage.ENGLISH)
        AppLanguage.entries.filter { it != AppLanguage.SYSTEM }.forEach { assertEquals(it.name, english, lines(it)) }
    }

    @Test fun theSleepLogCallsDirectPowerSupplyByItsName() = AppLanguage.entries.filter { it != AppLanguage.SYSTEM }.forEach { language ->
        val there = app.createConfigurationContext(Configuration(app.resources.configuration).apply { setLocale(Locale.forLanguageTag(language.tag)) }).resources
        val name = there.getString(R.string.direct_power_supply)
        assertEquals(language.name, 3, there.getStringArray(R.array.sleep_log).count { name in it })
    }

    @Test fun textFollowsTheLanguageWithoutARestart() {
        val tile = PanelTile.SLEEP.defaultLabel
        val preset = Presets.BUILT_INS.first().name
        RuntimeEnvironment.setQualifiers("+zh-rCN")
        app.resources.configuration.let { (app as android.app.Application).onConfigurationChanged(it) }
        assertNotEquals(tile, PanelTile.SLEEP.defaultLabel)
        assertNotEquals(preset, Presets.BUILT_INS.first().name)
        assertEquals("zh-CN", Words.language.value)
        assertEquals("a report stays English", tile, Words.inEnglish { PanelTile.SLEEP.defaultLabel })
    }

    /** With our keyboard selected, Android leaves the application's own resources in the system's language. */
    @Test fun pickedLanguageShowsWhileTheProcessKeepsTheSystems() {
        val tile = PanelTile.SLEEP.defaultLabel
        AppLanguage.pick(app, AppLanguage.CHINESE)
        assertEquals("en", app.resources.configuration.locales[0].language)
        assertNotEquals(tile, PanelTile.SLEEP.defaultLabel)
        assertEquals("zh-CN", Words.language.value)
        (app as android.app.Application).onConfigurationChanged(app.resources.configuration)
        assertEquals("zh-CN", Words.language.value)
        AppLanguage.pick(app, AppLanguage.SYSTEM)
        assertEquals(tile, PanelTile.SLEEP.defaultLabel)
    }

    /** After a boot the pick arrives without a word from Android, once the Thor is unlocked. */
    @Test fun pickThatArrivesUnnoticedShowsAtTheNextLook() {
        val tile = PanelTile.SLEEP.defaultLabel
        val android = app.getSystemService(LocaleManager::class.java)
        android.applicationLocales = LocaleList.forLanguageTags("zh-CN")
        assertEquals(tile, PanelTile.SLEEP.defaultLabel)
        Words.recheck()
        assertNotEquals(tile, PanelTile.SLEEP.defaultLabel)
        assertEquals("zh-CN", Words.language.value)
        android.applicationLocales = LocaleList.getEmptyLocaleList()
        Words.recheck()
        assertEquals(tile, PanelTile.SLEEP.defaultLabel)
    }

    /** Android picks the form by the language asked for, also when the text it finds is English. */
    @Test fun englishCountsTheEnglishWayOnAThorInALanguageTheAppLacks() {
        val lacking = listOf("ja", "ru", "th", "uk").filter { AppLanguage.of(it) == AppLanguage.SYSTEM }
        val counted = lacking.associateWith { tag ->
            RuntimeEnvironment.setQualifiers("+$tag")
            (app as android.app.Application).onConfigurationChanged(app.resources.configuration)
            assertEquals(tag, Words.language.value.substringBefore('-'))
            listOf(1, 2, 21).map { plural(R.plurals.apps, it) }
        }
        assertEquals(lacking.associateWith { listOf("1 app", "2 apps", "21 apps") }, counted)
    }

    @Test fun languageTagsFindTheirLanguage() {
        assertEquals(AppLanguage.CHINESE, AppLanguage.of("zh-Hans-CN"))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.of("en-GB"))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.of(""))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.of("cy"))
        assertEquals("a language the app doesn't have shows English", AppLanguage.ENGLISH, AppLanguage.shown("cy"))
    }

    @Test fun localesConfigMatchesAppLanguage() {
        val tags = mutableSetOf<String>()
        val xml = app.resources.getXml(R.xml.locales_config)
        try {
            var event = xml.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && xml.name == "locale") {
                    val name = xml.getAttributeValue("http://schemas.android.com/apk/res/android", "name")
                    if (!name.isNullOrEmpty()) tags += name
                }
                event = xml.next()
            }
        } finally {
            xml.close()
        }
        val expected = AppLanguage.entries.filter { it != AppLanguage.SYSTEM }.map { it.tag }.toSet()
        assertEquals(expected, tags)
    }

    @Test fun englishAndChineseResourcesResolve() {
        fun resourcesFor(locale: Locale) =
            app.createConfigurationContext(Configuration(app.resources.configuration).apply { setLocale(locale) }).resources

        val en = resourcesFor(Locale.ENGLISH)
        val zh = resourcesFor(Locale.SIMPLIFIED_CHINESE)

        assertEquals("Voimathor", en.getString(R.string.app_name))
        assertEquals("Follow system", en.getString(R.string.follow_system))
        assertEquals("跟随系统", zh.getString(R.string.follow_system))
        assertNotEquals(en.getStringArray(R.array.sleep_log).first(), zh.getStringArray(R.array.sleep_log).first())
        assertNotEquals(en.getStringArray(R.array.power_problems).first(), zh.getStringArray(R.array.power_problems).first())
    }
}
