package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DownloadUrlPolicyTest {
    @Test
    fun acceptsProgressiveHttpFilesAndExtensionlessDirectLinks() {
        assertTrue("https://cdn.example/movie.mp4?token=abc".isSupportedDownloadUrl())
        assertTrue("https://cdn.example/movie.mkv".isSupportedDownloadUrl())
        assertTrue("https://cdn.example/direct?id=123".isSupportedDownloadUrl())
    }

    @Test
    fun acceptsFiniteHlsManifestUrlsForOfflinePackaging() {
        assertTrue("https://cdn.example/master.m3u8?token=abc".isSupportedHlsDownloadUrl())
        assertTrue("https://cdn.example/video?format=m3u8&token=abc".isSupportedHlsDownloadUrl())
        assertFalse("https://cdn.example/manifest.mpd".isSupportedHlsDownloadUrl())
        assertFalse("magnet:?xt=urn:btih:abc".isSupportedHlsDownloadUrl())
    }

    @Test
    fun rejectsManifestAndSegmentOnlyUrls() {
        assertFalse("https://cdn.example/master.m3u8?token=abc".isSupportedDownloadUrl())
        assertFalse("https://cdn.example/manifest.mpd".isSupportedDownloadUrl())
        assertFalse("https://cdn.example/chunk.m4s".isSupportedDownloadUrl())
        assertFalse("magnet:?xt=urn:btih:abc".isSupportedDownloadUrl())
    }

    @Test
    fun rejectsManifestUrlsAdvertisedInQueryParameters() {
        assertFalse("https://cdn.example/video?format=m3u8&token=abc".isSupportedDownloadUrl())
        assertFalse("https://cdn.example/video?mime=application/vnd.apple.mpegurl".isSupportedDownloadUrl())
        assertFalse("https://cdn.example/video?type=application/dash+xml".isSupportedDownloadUrl())
    }

    @Test
    fun detectsManifestFilenamesEvenWhenTheUrlIsExtensionless() {
        assertTrue("master.m3u8".isStreamingManifestHint())
        assertTrue("manifest.mpd?token=abc".isStreamingManifestHint())
        assertFalse("episode-01.mkv".isStreamingManifestHint())
        assertFalse(null.isStreamingManifestHint())
    }
}
