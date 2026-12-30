package org.imdtv.iptvtv.ui

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale
import kotlinx.coroutines.flow.asStateFlow

/**
 * The app's language: the TV's by default, or one picked in Settings. Android 13+ keeps it as the system's per-app
 * language (also settable in the TV's own app settings); older Android keeps it here and applies it to the app's and
 * the activity's contexts.
 */
object AppLanguage {
    private val requested = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val pending = requested.asStateFlow()
    fun queue(tag: String) { if (tag.isEmpty() || tag in TAGS) requested.value = tag }
    fun applyPending(activity: Activity) {
        val tag = requested.value ?: return
        requested.value = null
        if (get(activity) != tag) set(activity, tag)
    }

    private val revision = kotlinx.coroutines.flow.MutableStateFlow(0L)
    val changes: kotlinx.coroutines.flow.StateFlow<Long> = revision.asStateFlow()

    private val language = kotlinx.coroutines.flow.MutableStateFlow(systemLocale(null).language.lowercase(Locale.ROOT))
    val effectiveLanguage: kotlinx.coroutines.flow.StateFlow<String> = language.asStateFlow()

    private fun systemLocale(ctx: Context?): Locale =
        if (Build.VERSION.SDK_INT >= 33 && ctx != null)
            ctx.getSystemService(LocaleManager::class.java).systemLocales[0]
        else android.content.res.Resources.getSystem().configuration.locales[0]

    /** Resolve the stored choice independently of Application resource updates. */
    fun refresh(ctx: Context) {
        val tag = get(ctx).substringBefore(',')
        language.value = (if (tag.isEmpty()) systemLocale(ctx) else Locale.forLanguageTag(tag))
            .language.lowercase(Locale.ROOT)
    }

    /** Offered in Settings, after "System default". Each is shown in its own language. */
    val TAGS = listOf("bs", "en", "fr", "es", "pl", "nl", "de", "it", "pt", "tr", "ro", "el", "sv", "sq")

    private const val PREFS = "app_language"
    private const val KEY = "tag"

    /** "" = the TV's language. */
    fun get(ctx: Context): String =
        if (Build.VERSION.SDK_INT >= 33) ctx.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags()
        else ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "").orEmpty()

    fun set(activity: Activity, tag: String) {
        if (Build.VERSION.SDK_INT >= 33) {
            // The system stores it and recreates the activity.
            activity.getSystemService(LocaleManager::class.java).applicationLocales =
                if (tag.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
            refresh(activity)
            revision.value++
            return
        }
        activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, tag).commit()
        // Strings made outside the screen (notices, errors) come from the app's context: switch it too.
        val app = activity.applicationContext
        @Suppress("DEPRECATION") app.resources.updateConfiguration(localized(app, tag).resources.configuration, app.resources.displayMetrics)
        refresh(activity)
        revision.value++
        activity.recreate()
    }

    /** For attachBaseContext (Application and Activity) before Android 13. */
    fun wrap(base: Context): Context = if (Build.VERSION.SDK_INT >= 33) base else localized(base, get(base))

    private fun localized(base: Context, tag: String): Context {
        val locale = if (tag.isEmpty()) systemLocale(base) else Locale.forLanguageTag(tag)
        return base.createConfigurationContext(Configuration(base.resources.configuration).apply { setLocale(locale) })
    }

    /** "Deutsch", "Ελληνικά", … */
    fun nativeName(tag: String): String = if (tag == "bs") "Bosanski" else Locale.forLanguageTag(tag).let { it.getDisplayLanguage(it) }.replaceFirstChar { it.titlecase(Locale.forLanguageTag(tag)) }
}
