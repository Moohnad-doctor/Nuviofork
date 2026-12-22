package com.nuvio.app.features.streams

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StreamQualityTest {
    private fun stream(name: String) = StreamItem(
        name = name,
        addonName = "Test",
        addonId = "test",
    )

    @Test
    fun detectsUhdAnd2160pAsFourK() {
        assertEquals("4K", stream("Anime 2160p HEVC").qualityBadgeLabel())
        assertEquals("4K", stream("Anime UHD BluRay").qualityBadgeLabel())
        assertEquals("4K", stream("Anime 3840x2160").qualityBadgeLabel())
    }

    @Test
    fun detectsCommonLowerResolutions() {
        assertEquals("1440p", stream("Anime 1440p").qualityBadgeLabel())
        assertEquals("2K", stream("Anime 2K").qualityBadgeLabel())
        assertEquals("1080p", stream("Anime WEB-DL 1080p").qualityBadgeLabel())
        assertEquals("720p", stream("Anime 720p").qualityBadgeLabel())
        assertEquals("480p", stream("Anime 480p").qualityBadgeLabel())
    }

    @Test
    fun prefersHighestAdvertisedResolution() {
        assertEquals("4K", stream("Anime 2160p 1080p").qualityBadgeLabel())
    }

    @Test
    fun doesNotInventAResolutionWhenMetadataHasNone() {
        assertNull(stream("Anime HEVC x265").qualityBadgeLabel())
    }
}
