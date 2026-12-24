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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class WordsTest {
    private val app: Context get() = ApplicationProvider.getApplicationContext()
    private val placeholder = Regex("""%\d+\$[a-z]|%[a-z]""")

    private fun texts(locale: Locale): Map<String, String> {
        val r = app.createConfigurationContext(Configuration(app.resources.configuration).apply { setLocale(locale) }).resources
        return R.string::class.java.fields.filter { r.getResourcePackageName(it.getInt(null)) == app.packageName }
            .associate { it.name to r.getString(it.getInt(null)) }
    }

    /** A placeholder lost in translation crashes or hides a number. Chinese may drop an English-only word such as it/them. */
    @Test fun chineseFillsInNothingEnglishDoesNot() {
        val english = texts(Locale.ENGLISH)
        val wrong = texts(Locale.SIMPLIFIED_CHINESE).filter { (name, text) ->
            !placeholder.findAll(english.getValue(name)).map { it.value }.toSet()
                .containsAll(placeholder.findAll(text).map { it.value }.toSet())
        }
        assertTrue("$wrong", wrong.isEmpty())
    }

    @Test fun theSleepLogHasTheSameLinesInBothLanguages() {
        fun lines(locale: Locale) = app.createConfigurationContext(Configuration(app.resources.configuration).apply { setLocale(locale) })
            .resources.getStringArray(R.array.sleep_log).toList()
        val english = lines(Locale.ENGLISH)
        val chinese = lines(Locale.SIMPLIFIED_CHINESE)
        assertEquals(english.size, chinese.size)
        assertEquals(english.map { l -> placeholder.findAll(l).map { it.value }.toList() }, chinese.map { l -> placeholder.findAll(l).map { it.value }.toList() })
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

    @Test fun languageTagsFindTheirLanguage() {
        assertEquals(AppLanguage.CHINESE, AppLanguage.of("zh-Hans-CN"))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.of("en-GB"))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.of(""))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.of("ru"))
        assertEquals("a language the app doesn't have shows English", AppLanguage.ENGLISH, AppLanguage.shown("ru"))
    }

    @Test fun pickedLanguageIsKept() {
        AppLanguage.pick(app, AppLanguage.CHINESE)
        assertEquals(AppLanguage.CHINESE, AppLanguage.picked(app))
        AppLanguage.pick(app, AppLanguage.SYSTEM)
        assertEquals(AppLanguage.SYSTEM, AppLanguage.picked(app))
    }
}
