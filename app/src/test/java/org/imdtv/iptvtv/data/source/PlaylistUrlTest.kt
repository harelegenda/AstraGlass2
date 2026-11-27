package org.imdtv.iptvtv.data.source

import org.imdtv.iptvtv.data.support.parseForm
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.URLEncoder

class PlaylistUrlTest {
    @Test fun explicitSchemesAndExactPathsQueriesAndTrailingSlashesArePreserved() {
        for (url in listOf("http://domain.tld:8080/", "https://domain.tld:8443/list/?token=a%2Fb+z&empty=", "HTTP://domain.tld:80/path/")) {
            assertEquals(url, playlistUrl(url))
            val form = parseForm("murl=" + URLEncoder.encode(url, "UTF-8"))
            assertEquals(url, playlistUrl(form.getValue("murl")))
        }
    }

    @Test fun bareDomainsWithPortsAndPathsUseHttp() {
        for (url in listOf("domain.tld:8080", "domain.tld:8080/list/?token=a%2Fb+z&empty=")) {
            assertEquals("http://$url", playlistUrl(url))
        }
        assertEquals("", playlistUrl(""))
        assertEquals("ftp://domain.tld/file", playlistUrl("ftp://domain.tld/file")) // validation rejects unsupported schemes
    }
}
