package org.imdtv.iptvtv.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class SupportRowTest {
    @Test fun supportLabelIsTheUrlWithoutScheme() {
        assertEquals(SUPPORT_URL.removePrefix("https://"), SUPPORT_LABEL)
        assertEquals("https://astraflow.stream", SUPPORT_URL)
    }

    @Test fun siteLabelIsTheSiteUrlWithoutSchemeOrSlash() {
        assertEquals("astraflow.stream", SITE_LABEL)
        assertEquals("https://$SITE_LABEL", SITE_URL)
    }

    @Test fun websiteLabelIsTheWebsiteUrlWithoutSchemeOrSlash() {
        assertEquals("astraflow.stream", WEBSITE_LABEL)
        assertEquals("https://$WEBSITE_LABEL", WEBSITE_URL)
    }
}
