package fi.voima.thor.core

import android.app.LocaleManager
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.icu.util.ULocale
import android.os.LocaleList
import androidx.annotation.ArrayRes
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.staticCompositionLocalOf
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

    /** Whether the text is English, also because the app doesn't have the language asked for. */
    @Volatile var showsEnglish = true
        private set

    /** [language] for dates and times: the process's own default can be the Thor's language, see [refresh]. */
    val locale: Locale get() = Locale.forLanguageTag(language.value)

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
        val tag = resources.configuration.locales[0].toLanguageTag()
        showsEnglish = AppLanguage.shown(tag) == AppLanguage.ENGLISH
        _language.value = tag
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

    /** Android picks the form by the language asked for, not by the text it finds: English text needs English resources. */
    internal fun count(@PluralsRes id: Int, count: Int, args: Array<out Any?>): String =
        (forced.get() ?: if (showsEnglish) english else resources).getQuantityString(id, count, count, *args)

    /** The list [id] in English and in the player's language, line by line. */
    internal fun pairs(@ArrayRes id: Int): List<Pair<String, String>> = english.getStringArray(id).zip(resources.getStringArray(id))

    /** Runs [block] with English text on this thread: a bug report has to be readable whatever the player's language. */
    fun <T> inEnglish(block: () -> T): T = within(english, block)

    /** Runs [block] on this thread with the text of [language], whatever the player's is. */
    fun <T> inLanguage(language: AppLanguage, block: () -> T): T =
        within(app.createConfigurationContext(Configuration().apply { setLocale(Locale.forLanguageTag(language.tag)) }).resources, block)

    private fun <T> within(from: Resources, block: () -> T): T {
        val before = forced.get()
        forced.set(from)
        try {
            return block()
        } finally {
            forced.set(before)
        }
    }
}

/** The text [id] in the player's language, with [args] filled in. */
fun str(@StringRes id: Int, vararg args: Any?): String = Words.get(id, args)

/** The text [id] in the form the player's language has for [count]: [count] is its first argument, [args] come after it. */
fun plural(@PluralsRes id: Int, count: Int, vararg args: Any?): String = Words.count(id, count, args)

/** "Wi-Fi, Bluetooth": [items] one after the other, with the comma of the player's language. */
fun listed(items: List<String>): String = items.reduceOrNull { all, next -> str(R.string.list_x_x, all, next) }.orEmpty()

/** Builds [content] again in the new language. For windows that, unlike an activity, live through a language change. */
@Composable
fun InLanguage(content: @Composable () -> Unit) {
    val language by Words.language.collectAsState()
    key(language) { content() }
}

/** Reads every text in [content] again in a new language, and keeps the rest: the page, the focus and what moves. */
@Composable
fun FollowsLanguage(content: @Composable () -> Unit) {
    val language by Words.language.collectAsState()
    // A new value of a static local has everything below it composed again, also what would be skipped otherwise.
    CompositionLocalProvider(LocalLanguage provides language, content = content)
}

/** The language in effect, as a tag: the key for text that is remembered. */
val LocalLanguage = staticCompositionLocalOf { "" }

/**
 * The languages the app has, each with its own name and a hello in it: a player has to recognise theirs whatever the app
 * is set to. Android keeps the pick, so it also shows under App languages in Android's settings.
 * Keep in sync with res/xml/locales_config.xml and androidResources.localeFilters in app/build.gradle.kts.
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

        /** The app's language for [tag], or the first of several: the same language in the same script, whatever the country. */
        fun of(tag: String?): AppLanguage {
            val asked = Locale.forLanguageTag(tag.orEmpty().substringBefore(','))
            return entries.firstOrNull {
                val own = Locale.forLanguageTag(it.tag)
                it != SYSTEM && own.language == asked.language && script(own) == script(asked)
            } ?: SYSTEM
        }

        /** Most tags leave the script out: zh-TW is Traditional Chinese, zh-CN Simplified. */
        private fun script(locale: Locale): String =
            locale.script.ifEmpty { ULocale.addLikelySubtags(ULocale.forLocale(locale)).script }

        fun picked(context: Context): AppLanguage =
            of(context.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags())

        fun pick(context: Context, language: AppLanguage) {
            if (picked(context) == language) return
            context.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(language.tag)
            Words.refresh()
        }
    }
}
