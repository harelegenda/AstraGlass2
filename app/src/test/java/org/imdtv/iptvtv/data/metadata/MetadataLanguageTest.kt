package org.imdtv.iptvtv.data.metadata

import org.junit.Assert.assertEquals
import org.junit.Test

class MetadataLanguageTest {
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
}
