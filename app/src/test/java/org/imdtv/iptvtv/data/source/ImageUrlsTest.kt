package org.imdtv.iptvtv.data.source

import org.junit.Assert.*
import org.junit.Test

class ImageUrlsTest {
    private val base = "https://provider.example/path/list.m3u?token=secret"

    @Test fun resolvesRelativePathsWithoutCopyingPlaylistQuery() {
        assertEquals("https://provider.example/path/images/1.jpg", relativeImageUrl("images/1.jpg", base))
        assertEquals("https://provider.example/images/1.jpg", relativeImageUrl("/images/1.jpg", base))
        assertEquals("https://cdn.example/1.jpg", relativeImageUrl("//cdn.example/1.jpg", base))
    }

    @Test fun preservesAbsoluteUrlsAndSkipsBlanks() {
        val image = "http://cdn.example/image.jpg?size=400&token=abc"
        assertEquals(image, relativeImageUrl(image, base))
        assertEquals("content://images/1", relativeImageUrl("content://images/1", base))
        assertNull(relativeImageUrl(null, base))
        assertNull(relativeImageUrl("  ", base))
    }
}
