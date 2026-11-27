package org.imdtv.iptvtv.ui.vod

import org.junit.Assert.*
import org.junit.Test

class EpisodeImageTest {
    @Test fun providerCoverIsDisplayedUntilEnrichmentSuppliesThumbnail() {
        assertEquals("cover", episodeImageCandidates("cover", "backdrop", "detail", "catalogue").first())
        assertEquals(listOf("maze", "backdrop", "detail", "catalogue"),
            episodeImageCandidates("maze", "backdrop", "detail", "catalogue"))
        assertEquals("catalogue", episodeImageCandidates(null, null, null, "catalogue").first())
    }

    @Test fun missingThumbnailUsesBackdropThenPosters() {
        assertEquals(listOf("backdrop", "detail", "catalogue"),
            episodeImageCandidates(null, "backdrop", "detail", "catalogue"))
    }

    @Test fun blankImagesAreSkippedAndCandidatesAreTrimmedAndDeduplicated() {
        assertEquals(listOf("poster"), episodeImageCandidates("", "  ", " poster ", "poster"))
    }

    @Test fun thumbnailFailureFallsBackToSeriesPoster() {
        val initial = EpisodeImageFallback(episodeImageCandidates("thumb", null, "poster", "catalogue"))
        assertEquals("thumb", initial.current)
        val failed = initial.failed("thumb")
        assertEquals("poster", failed.current)
        assertEquals(failed, failed.failed("thumb")) // stale callback must not skip the poster
        assertEquals("catalogue", failed.failed("poster").current)
        assertNull(failed.failed("poster").failed("catalogue").current)
    }

    @Test fun errorsWalkThroughEveryCandidateInOrder() {
        var state = EpisodeImageFallback(episodeImageCandidates("thumb", "backdrop", "detail", "catalogue"))
        for (url in listOf("thumb", "backdrop", "detail", "catalogue")) {
            assertEquals(url, state.current)
            state = state.failed(url)
        }
        assertNull(state.current)
        assertNull(EpisodeImageFallback(emptyList()).current)
    }
}
