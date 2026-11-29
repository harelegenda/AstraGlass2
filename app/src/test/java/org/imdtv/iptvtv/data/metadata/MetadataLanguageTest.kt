package org.imdtv.iptvtv.data.metadata

import org.junit.Assert.assertEquals
import org.junit.Test

@org.robolectric.annotation.Config(sdk = [25])
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class MetadataLanguageTest {
    @Test fun tmdbPolicyKeepsResolvedTargetAndNeutralMarkers() {
        assertEquals(listOf("hr-HR", "sr-RS", "en-US"), tmdbLanguageFallbacks("bs-BA"))
        assertEquals(listOf("de-DE", "en-US"), tmdbLanguageFallbacks("de-DE"))
        assertEquals(listOf("en-US"), tmdbLanguageFallbacks("en-US"))
        assertEquals("bs-BA", metadataLanguage("[MULTI-SUB] Show", "auto", "bs"))
        assertEquals("de-DE", metadataLanguage("GE| Show", "auto", "bs", "EXYU| Movies"))
        assertEquals("bs", DescriptionTranslator.targetCode("bs-BA"))
        assertEquals("hr", DescriptionTranslator.targetCode("hr-HR"))
        assertEquals("de", DescriptionTranslator.targetCode("de-DE"))
    }

    @Test fun separatorsAreTrimmedAfterYearExtraction() {
        for (separator in listOf("-", ":", "/", "|", "- / | :")) {
            assertEquals(MetadataSearchTitle("Name", 2026),
                metadataSearchTitle("Name $separator 2026 [MULTI-SUB]", null))
            assertEquals(MetadataSearchTitle("Name", 2025),
                metadataSearchTitle("Name $separator 2026 [MULTI-SUB]", 2025))
        }
    }
    @Test fun trailingTagSeparatorsAreRemovedWithoutYear() {
        for (tag in listOf("[MULTI-SUB]", "[MULTI-LANG]", "(-)", "[HD]", "(4K)", "HEVC")) {
            for (separator in listOf("-", ":", "/", "|")) {
                for (spacing in listOf("$separator ", " $separator", " $separator ", separator)) {
                    assertEquals("$spacing$tag", MetadataSearchTitle("Name", null),
                        metadataSearchTitle("Name$spacing$tag", null))
                }
            }
        }
        assertEquals(MetadataSearchTitle("Name", null), metadataSearchTitle("Name - / | : [MULTI-SUB]", null))
        assertEquals(MetadataSearchTitle("Name / Returns", null), metadataSearchTitle("Name / Returns [HD]", null))
    }
    @Test fun attachedHyphenYearsAreAnnotations() {
        for (title in listOf("Name-2026[MULTI-SUB]", "Name -2026[MULTI-SUB]", "Name 2026 [MULTI-SUB]", "Name-2026", "Name - 2026")) {
            assertEquals(MetadataSearchTitle("Name", 2026), metadataSearchTitle(title, null))
            assertEquals(MetadataSearchTitle("Name", 2025), metadataSearchTitle(title, 2025))
        }
        for (title in listOf("1917", "2001: A Space Odyssey"))
            assertEquals(MetadataSearchTitle(title, null), metadataSearchTitle(title, null))
    }
    @Test fun multiLanguageMarkersAreNeutralAndAllowFollowingCountryPrefixes() {
        for (marker in listOf("[MULTI-LANG]", "MULTI-LANG|", "[MULTILANG]", "MULTILANG|", "[multi-lang]", "multilang|")) {
            assertEquals(marker, "Show" to null, seriesPrefix("$marker Show"))
            assertEquals(marker, "Show" to "de-DE", seriesPrefix("$marker GE| Show"))
            assertEquals(marker, "de-DE", metadataLanguage("$marker GE| Show", "auto", "bs"))
            assertEquals(marker, "bs-BA", metadataLanguage("$marker Show", "auto", "bs"))
            assertEquals(marker, "de-DE", metadataLanguage("$marker Show", "auto", "de"))
            assertEquals(marker, "bs-BA", metadataLanguage("Show", "auto", "bs", "$marker Movies"))
            assertEquals(marker, "de-DE", metadataLanguage("Show", "auto", "bs", "$marker GE| Movies"))
        }
    }
    @Test fun providerTagsAndReleaseYearAreCleanedWithoutChangingNumericTitles() {
        val markers = listOf("[MULTI]", "[MULTI-LANG]", "[MULTILANG]", "(MULTI)", "(MULTI-LANG)",
            "[MULTI-SUB]", "[MULTISUB]", "[4K]", "[UHD]", "[FHD]", "[HD]", "(4K)", "4K", "FHD", "HEVC")
        for (marker in markers) {
            for (separator in listOf(" - ", " | ", " : ", " ")) {
                assertEquals("$marker$separator", MetadataSearchTitle("Gabriella", 2026),
                    metadataSearchTitle("Gabriella 2026$separator$marker", null))
            }
            assertEquals(MetadataSearchTitle("Gabriella Returns", 2026),
                metadataSearchTitle("Gabriella $marker Returns (2026)", null))
        }
        assertEquals(MetadataSearchTitle("Gabriella", 2025), metadataSearchTitle("Gabriella 2026 - [MULTI]", 2025))
        for (title in listOf("1917", "2001: A Space Odyssey", "Multiverse", "HDMI", "The 4Kings")) {
            assertEquals(MetadataSearchTitle(title, null), metadataSearchTitle(title, null))
        }
        for (marker in listOf("[MULTI]", "[MULTI-LANG]")) {
            val title = "Gabriella 2026 - $marker"
            val category = "[MULTI-LANG] Top 2026 Movies"
            assertEquals("bs-BA", metadataLanguage(title, "auto", "bs", category))
            assertEquals("de-DE", metadataLanguage(title, "auto", "de", category))
            assertEquals(listOf("bs-BA", "hr-HR", "sr-RS", "en-US"), languageFallbacks(metadataLanguage(title, "auto", "bs", category)))
            assertEquals(listOf("de-DE", "en-US"), languageFallbacks(metadataLanguage(title, "auto", "de", category)))
        }
    }
    @Test fun multilingualGenreMappingAndProviderDates() {
        assertEquals(setOf(16, 35, 99, 10751), metadataGenres("Animacija / Kom\u00f6die | Dokumentarac; Porodi\u010dni", org.imdtv.iptvtv.data.model.Kind.MOVIE))
        assertEquals(setOf(10759, 10765, 80), metadataGenres("Action, Adventure / SF | Krimi", org.imdtv.iptvtv.data.model.Kind.SERIES))
        assertEquals(emptySet<Int>(), metadataGenres("Unknown / Horror / Romance", org.imdtv.iptvtv.data.model.Kind.SERIES))
        assertEquals(2026, org.imdtv.iptvtv.data.source.yearOf("2026-12-31"))
        assertEquals(2026, org.imdtv.iptvtv.data.source.yearOf("31.12.2026"))
        assertEquals(null, org.imdtv.iptvtv.data.source.yearOf("junk"))
    }
    @Test fun emptyPlaceholdersAndSubtitleVariantsAreRemovedAroundTags() {
        val markers = listOf("[MULTI-SUB]", "[MULTISUB]", "(MULTI-SUB)", "(MULTISUB)",
            "MULTI-SUB", "MULTISUB", "[SUB]", "[MULTI SUB]", "(MULTI SUB)", "[MULTI-LANG]")
        for (marker in markers) for (empty in listOf("(-)", "()", "( )", "[-]", "[]")) {
            for (suffix in listOf("$empty $marker", "$marker $empty", "[HD] $empty $marker", "$empty - $marker | []")) {
                assertEquals(suffix, MetadataSearchTitle("Name des Films", null),
                    metadataSearchTitle("Name des Films : $suffix", null))
                assertEquals(suffix, MetadataSearchTitle("Name des Films", 2025),
                    metadataSearchTitle("Name des Films (2025) $suffix", null))
                assertEquals(suffix, MetadataSearchTitle("Name des Films Returns", null),
                    metadataSearchTitle("Name des Films $suffix Returns", null))
            }
            assertEquals("de-DE", metadataLanguage("$empty $marker GE| Name des Films", "auto", "bs"))
        }
        assertEquals(MetadataSearchTitle("Name des Films (Director's Cut)", null),
            metadataSearchTitle("Name des Films (Director's Cut) (-) [MULTI-SUB]", null))
    }
}
