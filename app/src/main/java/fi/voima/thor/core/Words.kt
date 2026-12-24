package fi.voima.thor.core

import android.app.LocaleManager
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import androidx.annotation.ArrayRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import fi.voima.thor.R
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The app's text for code without a context: enums, stores and services. It follows the language the player picked for
 * Voimathor, else the Thor's. The root helpers run without an application and show nothing to a player, so they must not
 * use it.
 */
object Words {
    private lateinit var app: Context
    @Volatile private lateinit var resources: Resources
    private var taken: LocaleList? = null
    private lateinit var english: Resources
    private val forced = ThreadLocal<Resources>()
    private val _language = MutableStateFlow("")

    /** The language in effect, as a tag. State that holds text is built again when it changes. */
    val language: StateFlow<String> = _language.asStateFlow()

    fun install(context: Context) {
        app = context.applicationContext ?: context
        refresh()
        english = app.createConfigurationContext(Configuration(app.resources.configuration).apply { setLocale(Locale.ENGLISH) }).resources
        app.registerComponentCallbacks(object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) = refresh()

            @Deprecated("Deprecated in Java")
            override fun onLowMemory() = Unit
        })
    }

    /**
     * Takes the picked language from Android's own record. The application's resources can't be trusted with it: while our
     * keyboard is the selected input method, Android gives the whole process the system's language, and it reports no
     * change when the player picks another one.
     */
    fun refresh() {
        val picked = picked()
        taken = picked
        val from = if (picked == null || picked.isEmpty) app
        else app.createConfigurationContext(Configuration().apply { setLocales(picked) })
        resources = from.resources
        _language.value = resources.configuration.locales[0].toLanguageTag()
    }

    /**
     * For moments where the pick can have changed unnoticed: right after a boot Android hands out no picked language until
     * the Thor is unlocked, and a pick made in Android's own settings goes unreported while our keyboard is selected.
     */
    fun recheck() {
        if (picked() != taken) refresh()
    }

    private fun picked(): LocaleList? =
        runCatching { app.getSystemService(LocaleManager::class.java).applicationLocales }.getOrNull()

    internal fun get(@StringRes id: Int, args: Array<out Any?>): String {
        val from = forced.get() ?: resources
        return if (args.isEmpty()) from.getString(id) else from.getString(id, *args)
    }

    /** The list [id] in English and in the player's language, line by line. */
    internal fun pairs(@ArrayRes id: Int): List<Pair<String, String>> = english.getStringArray(id).zip(resources.getStringArray(id))

    /** Runs [block] with English text on this thread: a bug report has to be readable whatever the player's language. */
    fun <T> inEnglish(block: () -> T): T {
        val before = forced.get()
        forced.set(english)
        try {
            return block()
        } finally {
            forced.set(before)
        }
    }
}

/** The text [id] in the player's language, with [args] filled in. */
fun str(@StringRes id: Int, vararg args: Any?): String = Words.get(id, args)

/** Builds [content] again in the new language. For windows that, unlike an activity, live through a language change. */
@Composable
fun InLanguage(content: @Composable () -> Unit) {
    val language by Words.language.collectAsState()
    key(language) { content() }
}

/**
 * The languages the app has, each with its own name and a hello in it: a player has to recognise theirs whatever the app
 * is set to. Android keeps the pick, so it also shows under App languages in Android's settings.
 */
enum class AppLanguage(val tag: String, private val ownName: String, val hello: String) {
    SYSTEM("", "", ""), ENGLISH("en", "English", "Hello!"), CHINESE("zh-CN", "简体中文", "你好！");

    val label: String get() = if (this == SYSTEM) str(R.string.follow_system) else ownName

    companion object {
        /** The language text shows in when Android asks for [tag]: English for one the app doesn't have. */
        fun shown(tag: String?): AppLanguage = of(tag).takeIf { it != SYSTEM } ?: ENGLISH

        /** The language Follow system gives on this Thor. */
        fun ofSystem(context: Context): AppLanguage =
            context.getSystemService(LocaleManager::class.java).systemLocales.toLanguageTags().split(',')
                .map(::of).firstOrNull { it != SYSTEM } ?: ENGLISH

        fun of(tag: String?): AppLanguage {
            val language = Locale.forLanguageTag(tag.orEmpty()).language
            return entries.firstOrNull { it != SYSTEM && Locale.forLanguageTag(it.tag).language == language } ?: SYSTEM
        }

        fun picked(context: Context): AppLanguage =
            of(context.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags())

        fun pick(context: Context, language: AppLanguage) {
            if (picked(context) == language) return
            context.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(language.tag)
            Words.refresh()
        }
    }
}
