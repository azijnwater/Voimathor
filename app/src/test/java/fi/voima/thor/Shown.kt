package fi.voima.thor

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import java.util.Locale

/**
 * The English app text [english], whole or a part of it, as the language under test shows it, so one test can walk the
 * app in any language. One English word can have several translations; [onScreen] picks the one that is there.
 */
fun shown(english: String, onScreen: (String) -> Boolean = { true }): String {
    val app = ApplicationProvider.getApplicationContext<Context>()
    if (app.resources.configuration.locales[0].language == "en") return english
    val en = app.createConfigurationContext(Configuration(app.resources.configuration).apply { setLocale(Locale.ENGLISH) }).resources
    val ids = R.string::class.java.fields.map { it.getInt(null) }
    val whole = ids.filter { en.getText(it).toString() == english }.map { app.resources.getText(it).toString() }
    val part = ids.filter { english in en.getText(it) }.map { app.resources.getText(it).toString().substringBefore('%') }
    return whole.firstOrNull(onScreen) ?: whole.firstOrNull() ?: part.firstOrNull() ?: english
}
