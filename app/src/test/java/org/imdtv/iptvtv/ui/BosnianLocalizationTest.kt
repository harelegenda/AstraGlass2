package org.imdtv.iptvtv.ui

import android.app.Activity
import android.app.Application
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.imdtv.iptvtv.R
import org.imdtv.iptvtv.data.repo.ConfigurationError
import org.imdtv.iptvtv.data.repo.ConfigurationErrorReason
import org.imdtv.iptvtv.data.settings.SUBTITLE_LANGUAGES
import org.imdtv.iptvtv.data.remote.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.w3c.dom.Element

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25], application = Application::class)
class BosnianLocalizationTest {
    @Test fun timingLabelsAreLocalized() {
        for (id in listOf(R.string.vod_os_sync, R.string.vod_os_set_now, R.string.vod_os_previous_cue,
            R.string.vod_os_next_cue, R.string.vod_os_sync_range, R.string.vod_os_fps_detected)) {
            val texts = listOf("en", "de", "bs").map { localized(it).getString(id) }
            assertEquals(3, texts.distinct().size)
        }
    }
    @Test fun subtitleSaveFeedbackIsLocalized() {
        for (id in listOf(R.string.set_b_os_remove, R.string.vod_os_delay_applying, R.string.vod_os_delay_applied, R.string.vod_os_auth_error, R.string.vod_os_http_error, R.string.set_b_os_saved, R.string.set_b_os_empty, R.string.set_b_os_save_error, R.string.set_b_os_received)) {
            val texts = listOf("en", "de", "bs").map { localized(it).getString(id) }
            assertTrue(texts.all { it.isNotBlank() })
            assertEquals(3, texts.distinct().size)
        }
    }
    @Test fun onlineSubtitleLabelsAreLocalized() {
        assertTrue(SUBTITLE_LANGUAGES.contains("sr"))
        assertEquals("Jezik online titlova", localized("bs").getString(R.string.set_b_os_language))
        for (tag in listOf("en", "de", "bs")) {
            assertTrue(localized(tag).getString(R.string.set_b_os_help).contains("opensubtitles.com/consumers"))
            assertTrue(localized(tag).getString(R.string.vod_os_setup).isNotBlank())
        }
    }
    @Test fun backupStorageLabelsAreLocalized() {
        assertEquals("Device storage", localized("en").getString(R.string.backup_device))
        assertEquals("Ger\u00e4tespeicher", localized("de").getString(R.string.backup_device))
        assertEquals("Memorija ure\u0111aja", localized("bs").getString(R.string.backup_device))
    }
    @Test fun smbFolderBrowserIsLocalized() {
        assertEquals("Odaberi mapu", localized("bs").getString(R.string.rec_smb_choose))
        assertEquals("Ordner w\u00e4hlen", localized("de").getString(R.string.rec_smb_choose))
        assertEquals("Choose folder", localized("en").getString(R.string.rec_smb_choose))
    }
    @Test fun recordingConflictActionsAreLocalized() {
        assertEquals("Continue recording", localized("en").getString(R.string.rec_live_keep))
        assertEquals("Aufnahme fortsetzen", localized("de").getString(R.string.rec_live_keep))
        assertEquals("Nastavi snimanje", localized("bs").getString(R.string.rec_live_keep))
        for (tag in listOf("en", "de", "bs")) {
            assertTrue(localized(tag).getString(R.string.rec_live_conflict_body, "News").contains("News"))
        }
    }
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val locale = Locale.forLanguageTag("bs")
    private fun localized(tag: String): Context = context.createConfigurationContext(
        Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) })
    private val resDir get() = File("src/main/res").takeIf { it.isDirectory } ?: File("app/src/main/res")
    private fun elements(folder: String): Map<String, Element> {
        val result = linkedMapOf<String, Element>()
        File(resDir, folder).listFiles()!!.filter { it.extension == "xml" }.forEach { file ->
            val children = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement.childNodes
            for (i in 0 until children.length) {
                val item = children.item(i) as? Element ?: continue
                if (item.tagName !in setOf("string", "plurals")) continue
                val key = "${item.tagName}:${item.getAttribute("name")}"
                assertNull("Duplicate resource $key", result.put(key, item))
            }
        }
        return result
    }
    private fun variants(element: Element): List<Element> = (0 until element.childNodes.length)
        .mapNotNull { element.childNodes.item(it) as? Element }
    private fun placeholders(value: String) = Regex("%(?:[0-9]+\\$)?[0-9.]*[sdf%]")
        .findAll(value).map { it.value }.toList().sorted()


    @Test fun vodShowAllHasExactTranslations() {
        assertEquals("Show all", localized("en").getString(R.string.vod_show_all))
        assertEquals("Alle anzeigen", localized("de").getString(R.string.vod_show_all))
        assertEquals("Prikaži sve", localized("bs").getString(R.string.vod_show_all))
    }

    @Test fun scottishSportsResourcesAreAbsentInEveryLocale() {
        resDir.listFiles()!!.filter { it.isDirectory && (it.name == "values" || it.name.startsWith("values-")) }.forEach { dir ->
            dir.listFiles()!!.filter { it.extension == "xml" }.forEach { file ->
                assertFalse(file.path, Regex("sports_[^\\s\"<]*(scotland|scottish)|sco\\.(tennents|cis)", RegexOption.IGNORE_CASE)
                    .containsMatchIn(file.readText()))
            }
        }
    }

    @Test fun bosnianHasEveryBaseKeyAndPreservesFormatsAndEscapes() {
        val base = elements("values")
        val bs = elements("values-bs")
        assertEquals(base.keys, bs.keys)
        assertEquals(setOf("strings_goal_api.xml", "strings_live.xml", "strings_recording.xml", "strings_remote.xml", "strings_set_a.xml",
            "strings_set_b.xml", "strings_sports.xml", "strings_tmdb.xml", "strings_vod.xml"),
            File(resDir, "values-bs").listFiles()!!.map { it.name }.toSet())
        base.forEach { (key, source) ->
            val translated = bs.getValue(key)
            val sourceText = if (source.tagName == "plurals") variants(source).first().textContent else source.textContent
            val translations = if (source.tagName == "plurals") variants(translated).map { it.textContent } else listOf(translated.textContent)
            translations.forEach { text ->
                assertTrue("Empty $key", text.isNotBlank())
                assertEquals("Format $key", placeholders(sourceText), placeholders(text))
                for (escape in listOf("\\n", "\\\\")) {
                    assertEquals("Escape $escape in $key", Regex(Regex.escape(escape)).findAll(sourceText).count(),
                        Regex(Regex.escape(escape)).findAll(text).count())
                }
                assertFalse("Unescaped apostrophe in $key", Regex("(?<!\\\\)'").containsMatchIn(text))
            }
        }
        assertEquals(13, bs.values.count { it.tagName == "plurals" })
    }

    @Test fun allBosnianPluralsResolveTheCorrectForms() {
        val resources = localized("bs").resources
        val samples = listOf(0, 1, 2, 3, 4, 5, 10, 11, 12, 13, 14, 20, 21, 22, 24, 25, 101, 111, 112)
        elements("values-bs").values.filter { it.tagName == "plurals" }.forEach { plural ->
            val forms = variants(plural).associate { it.getAttribute("quantity") to it.textContent }
            assertEquals(setOf("one", "few", "other"), forms.keys)
            val id = resources.getIdentifier(plural.getAttribute("name"), "plurals", context.packageName)
            assertNotEquals(0, id)
            samples.forEach { count ->
                val category = when {
                    count % 10 == 1 && count % 100 != 11 -> "one"
                    count % 10 in 2..4 && count % 100 !in 12..14 -> "few"
                    else -> "other"
                }
                assertEquals("${plural.getAttribute("name")}($count)",
                    String.format(locale, forms.getValue(category), count), resources.getQuantityString(id, count, count))
            }
        }
    }

    @Test fun languageSelectionPersistsAndWrapsContextsOnOlderAndroid() {
        assertTrue("bs" in AppLanguage.TAGS)
        assertTrue("bs" in SUBTITLE_LANGUAGES)
        assertEquals("Bosanski", AppLanguage.nativeName("bs"))
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        try {
            val activity = controller.get()
            val revision = AppLanguage.changes.value
            AppLanguage.set(activity, "bs")
            assertEquals(revision + 1, AppLanguage.changes.value)
            assertEquals("bs", AppLanguage.get(context))
            val wrapped = AppLanguage.wrap(context)
            assertEquals("bs", wrapped.resources.configuration.locales[0].language)
            assertEquals("Postavke", wrapped.getString(R.string.set_b_settings))
            AppLanguage.set(activity, "")
            assertEquals("", AppLanguage.get(context))
        } finally {
            context.getSharedPreferences("app_language", Context.MODE_PRIVATE).edit().clear().commit()
            controller.destroy()
        }
    }

    @Test @Config(sdk = [33]) fun languageSelectionUsesAndroidApplicationLocales() {
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        val manager = context.getSystemService(LocaleManager::class.java)
        try {
            val revision = AppLanguage.changes.value
            AppLanguage.set(controller.get(), "bs")
            assertEquals(revision + 1, AppLanguage.changes.value)
            assertEquals("bs", manager.applicationLocales.toLanguageTags())
            assertEquals("bs", AppLanguage.get(context))
            assertEquals("Postavke", localized(AppLanguage.get(context)).getString(R.string.set_b_settings))
            AppLanguage.set(controller.get(), "")
            assertTrue(manager.applicationLocales.isEmpty)
        } finally {
            manager.applicationLocales = LocaleList.getEmptyLocaleList()
            controller.destroy()
        }
    }

    @Test fun bosnianIsDeclaredInAndroidLanguageConfiguration() {
        val document = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File(resDir, "xml/locales_config.xml"))
        val locales = document.getElementsByTagName("locale")
        val tags = (0 until locales.length).map {
            (locales.item(it) as Element).getAttributeNS("http://schemas.android.com/apk/res/android", "name")
        }
        assertEquals(AppLanguage.TAGS.toSet(), tags.toSet())
    }

    @Test fun remoteErrorsAreLocalizedFromCodesWithoutRawExceptionMessages() {
        val states = ConfigurationErrorReason.entries.map { reason ->
            RemoteState(RemoteStatus.ERROR, failure = RemoteFailure.INVALID_RESPONSE,
                validationError = ConfigurationError("playlist.url", reason))
        }
        for (tag in listOf("en", "de", "bs")) {
            val ctx = localized(tag)
            states.forEach { state ->
                val text = remoteFailureText(ctx, state)!!
                assertTrue(text.contains("playlist.url"))
                assertFalse(text.contains(state.validationError!!.reason.name))
            }
            val host = remoteFailureText(ctx, states.last())!!
            assertTrue(host.contains(when (tag) {
                "de" -> "Host fehlt"
                "bs" -> "Nedostaje naziv servera"
                else -> "Host is missing"
            }))
            val http = remoteFailureText(ctx, RemoteState(RemoteStatus.ERROR, httpStatus = 400, errorCode = "invalid_request"))!!
            assertTrue(http.contains("HTTP 400, invalid_request"))
            assertTrue(http.contains(ctx.getString(R.string.remote_invalid_request)))
        }
        val bs = localized("bs")
        assertEquals("ID uređaja", bs.getString(R.string.remote_device_id))
        assertEquals("Ključ uređaja", bs.getString(R.string.remote_device_key))
        RemoteFailure.entries.forEach { failure ->
            assertFalse(remoteFailureText(bs, RemoteState(RemoteStatus.ERROR, failure = failure)).isNullOrBlank())
        }
    }

    @Test fun metadataSettingsResolveInAllThreeLanguages() {
        for (tag in listOf("en", "de", "bs")) {
            val ctx = localized(tag)
            for (id in listOf(R.string.metadata_translate, R.string.metadata_translate_help,
                R.string.metadata_store, R.string.metadata_store_help, R.string.metadata_cache_clear,
                R.string.metadata_cache_clearing, R.string.metadata_cache_cleared, R.string.metadata_cache_error))
                assertTrue(ctx.getString(id).isNotBlank())
            assertTrue(ctx.getString(R.string.metadata_cache_size, "2 KB").contains("2 KB"))
        }
    }

    @Test fun tennisAndAustriaResolveInEnglishGermanAndBosnian() {
        for ((tag, expected) in mapOf(
            "en" to listOf("Tennis", "Austria", "Austrian Bundesliga"),
            "de" to listOf("Tennis", "\u00d6sterreich", "\u00d6sterreichische Bundesliga"),
            "bs" to listOf("Tenis", "Austrija", "Austrijska Bundesliga"))) {
            val ctx = localized(tag)
            assertEquals(expected, listOf(ctx.getString(R.string.sports_sport_tennis),
                ctx.getString(R.string.sports_region_austria), ctx.getString(R.string.sports_competition_austrian_bundesliga)))
            assertTrue(ctx.getString(R.string.sports_tennis_set, 1).contains("1"))
        }
    }
}
