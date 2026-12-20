package com.nuvio.app.features.downloads

import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AndroidDownloadTransferTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun resumesPartialFileWithRangeAndValidator(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 5-10/11")
                .setHeader("ETag", "\"version-1\"").setBody(" world"))
            val directory = temporary.newFolder()
            File(directory, "video.mkv.part").writeText("hello")

            val output = transferAndroidDownload(downloadItem(server.url("/video").toString()), directory,
                "\"version-1\"", onHeaders = { _, _ -> }, onProgress = { _, _ -> })

            assertEquals("hello world", output.readText())
            val request = server.takeRequest()
            assertEquals("bytes=5-", request.getHeader("Range"))
            assertEquals("\"version-1\"", request.getHeader("If-Range"))
            assertEquals("identity", request.getHeader("Accept-Encoding"))
            assertEquals("Bearer test", request.getHeader("Authorization"))
        }
    }

    @Test
    fun ignoredRangeRestartsInsteadOfAppending(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("new file"))
            val directory = temporary.newFolder()
            File(directory, "video.mkv.part").writeText("old prefix")
            val output = transferAndroidDownload(downloadItem(server.url("/video").toString()), directory,
                null, onHeaders = { _, _ -> }, onProgress = { _, _ -> })
            assertEquals("new file", output.readText())
        }
    }

    @Test
    fun unsatisfiedRangeRetriesFromZero(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(416))
            server.enqueue(MockResponse().setBody("replacement"))
            val directory = temporary.newFolder()
            File(directory, "video.mkv.part").writeText("old prefix")
            val output = transferAndroidDownload(downloadItem(server.url("/video").toString()), directory,
                null, onHeaders = { _, _ -> }, onProgress = { _, _ -> })
            assertEquals("replacement", output.readText())
            assertEquals("bytes=10-", server.takeRequest().getHeader("Range"))
            assertNull(server.takeRequest().getHeader("Range"))
        }
    }

    @Test
    fun mismatchedRangeDoesNotCorruptThePartialFile(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 2-4/5").setBody("bad"))
            val directory = temporary.newFolder()
            val partial = File(directory, "video.mkv.part").apply { writeText("hello") }
            assertFailsWith<IOException> {
                transferAndroidDownload(downloadItem(server.url("/video").toString()), directory,
                    null, onHeaders = { _, _ -> }, onProgress = { _, _ -> })
            }
            assertEquals("hello", partial.readText())
        }
    }

    @Test
    fun rejectsPlaylistManifestEvenWhenTheLinkLooksLikeAVideo(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "application/vnd.apple.mpegurl")
                    .setBody("#EXTM3U\n#EXTINF:10,\nsegment-1.ts\n"),
            )
            val directory = temporary.newFolder()
            assertFailsWith<UnsupportedDownloadResponseException> {
                transferAndroidDownload(
                    downloadItem(server.url("/movie.mp4").toString()),
                    directory,
                    null,
                    onHeaders = { _, _ -> },
                    onProgress = { _, _ -> },
                )
            }
            assertFalse(File(directory, "video.mkv.part").exists())
            assertFalse(File(directory, "video.mkv").exists())
        }
    }

    @Test
    fun rejectsHtmlErrorPagesWithoutSavingThemAsVideo(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("<!doctype html><html><body>Access denied</body></html>"))
            val directory = temporary.newFolder()
            assertFailsWith<UnsupportedDownloadResponseException> {
                transferAndroidDownload(
                    downloadItem(server.url("/movie.mp4").toString()),
                    directory,
                    null,
                    onHeaders = { _, _ -> },
                    onProgress = { _, _ -> },
                )
            }
            assertFalse(File(directory, "video.mkv").exists())
        }
    }

    @Test
    fun truncatedResponseNeverBecomesCompletedFile(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("abcdefghij").setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
            val directory = temporary.newFolder()
            assertFailsWith<IOException> {
                transferAndroidDownload(downloadItem(server.url("/video").toString()), directory,
                    null, onHeaders = { _, _ -> }, onProgress = { _, _ -> })
            }
            assertFalse(File(directory, "video.mkv").exists())
            assertTrue(File(directory, "video.mkv.part").length() < 10)
        }
    }

    @Test
    fun cancellationClosesBlockedSocketPromptlyAndKeepsPartialBytes(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("abcdefghij").throttleBody(1, 10, TimeUnit.SECONDS))
            val directory = temporary.newFolder()
            val task = async(Dispatchers.Default) {
                transferAndroidDownload(downloadItem(server.url("/video").toString()), directory,
                    null, onHeaders = { _, _ -> }, onProgress = { _, _ -> })
            }
            withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) }
            withTimeout(5_000) {
                while (File(directory, "video.mkv.part").length() == 0L) delay(10)
            }
            withTimeout(2_000) { task.cancelAndJoin() }
            assertEquals(1L, File(directory, "video.mkv.part").length())
            assertFalse(File(directory, "video.mkv").exists())
        }
    }


    @Test
    fun downloadsClearHlsVodIntoAPlayableOfflinePackage(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse().setBody(
                    "#EXTM3U\\n#EXT-X-VERSION:3\\n#EXT-X-TARGETDURATION:6\\n" +
                        "#EXTINF:6,\\nsegment-1.ts\\n#EXTINF:6,\\nsegment-2.ts\\n#EXT-X-ENDLIST\\n",
                ),
            )
            server.enqueue(MockResponse().setBody("first-segment"))
            server.enqueue(MockResponse().setBody("second-segment"))
            val directory = temporary.newFolder()
            val entry = transferAndroidHlsDownload(
                downloadItem(server.url("/master.m3u8").toString(), id = "hls-download")
                    .copy(fileName = "episode.m3u8", isHlsStream = true),
                directory,
            ) {}

            assertTrue(entry.isFile)
            val manifest = entry.readText()
            assertTrue(manifest.contains("video-segment-00000.ts"))
            assertTrue(manifest.contains("video-segment-00001.ts"))
            assertTrue(File(entry.parentFile, "video-segment-00000.ts").readText() == "first-segment")
            assertTrue(File(entry.parentFile, "video-segment-00001.ts").readText() == "second-segment")
            assertTrue(manifest.contains("#EXT-X-ENDLIST"))
        }
    }

    @Test
    fun downloadsHlsMasterWithSeparateAudioPlaylist(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse().setBody(
                    "#EXTM3U\\n" +
                        "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\\"audio\\",NAME=\\"Main\\",DEFAULT=YES,AUTOSELECT=YES,URI=\\"audio.m3u8\\"\\n" +
                        "#EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=1280x720,AUDIO=\\"audio\\"\\nvideo.m3u8\\n",
                ),
            )
            server.enqueue(
                MockResponse().setBody(
                    "#EXTM3U\\n#EXT-X-TARGETDURATION:6\\n#EXTINF:6,\\nvideo.ts\\n#EXT-X-ENDLIST\\n",
                ),
            )
            server.enqueue(
                MockResponse().setBody(
                    "#EXTM3U\\n#EXT-X-TARGETDURATION:6\\n#EXTINF:6,\\naudio.ts\\n#EXT-X-ENDLIST\\n",
                ),
            )
            server.enqueue(MockResponse().setBody("video-segment"))
            server.enqueue(MockResponse().setBody("audio-segment"))
            val directory = temporary.newFolder()
            val entry = transferAndroidHlsDownload(
                downloadItem(server.url("/master.m3u8").toString(), id = "hls-av")
                    .copy(fileName = "episode.m3u8", isHlsStream = true),
                directory,
            ) {}

            val master = entry.readText()
            assertTrue(master.contains("URI=\\"audio.m3u8\\""))
            assertTrue(master.contains("video.m3u8"))
            assertTrue(File(entry.parentFile, "audio.m3u8").isFile)
            assertTrue(File(entry.parentFile, "video.m3u8").isFile)
        }
    }

    @Test
    fun refusesLiveHlsPlaylistsInsteadOfSavingAnIncompleteEpisode(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("#EXTM3U\\n#EXTINF:6,\\nsegment.ts\\n"))
            val directory = temporary.newFolder()
            assertFailsWith<UnsupportedDownloadResponseException> {
                transferAndroidHlsDownload(
                    downloadItem(server.url("/live.m3u8").toString(), id = "live-hls")
                        .copy(fileName = "live.m3u8", isHlsStream = true),
                    directory,
                ) {}
            }
            assertFalse(File(directory, "live.m3u8.hls/index.m3u8").exists())
        }
    }

    @Test
    fun decryptsAes128HlsSegmentsBeforeWritingTheOfflinePlaylist(): Unit = runBlocking {
        MockWebServer().use { server ->
            val key = ByteArray(16) { (it + 1).toByte() }
            val iv = ByteArray(16) { (it + 5).toByte() }
            val plain = "arabic-anime-audio-video-segment".toByteArray()
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            val encrypted = cipher.doFinal(plain)
            val ivText = iv.joinToString("") { "%02x".format(it) }

            server.enqueue(
                MockResponse().setBody(
                    "#EXTM3U\\n#EXT-X-TARGETDURATION:6\\n" +
                        "#EXT-X-KEY:METHOD=AES-128,URI=\\"key.bin\\",IV=0x$ivText\\n" +
                        "#EXTINF:6,\\nsegment.ts\\n#EXT-X-ENDLIST\\n",
                ),
            )
            server.enqueue(MockResponse().setBody(okio.Buffer().write(key)))
            server.enqueue(MockResponse().setBody(okio.Buffer().write(encrypted)))
            val directory = temporary.newFolder()
            val entry = transferAndroidHlsDownload(
                downloadItem(server.url("/encrypted.m3u8").toString(), id = "encrypted-hls")
                    .copy(fileName = "encrypted.m3u8", isHlsStream = true),
                directory,
            ) {}

            val savedSegment = File(entry.parentFile, "video-segment-00000.ts").readBytes()
            assertContentEquals(plain, savedSegment)
            assertTrue(entry.readText().contains("#EXT-X-KEY:METHOD=NONE"))
        }
    }



    @Test
    fun resolvesHlsSegmentsAgainstTheFinalRedirectedPlaylistUrl(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .setHeader("Location", "/cdn/master.m3u8"),
            )
            server.enqueue(
                MockResponse().setBody(
                    "#EXTM3U\\n#EXT-X-TARGETDURATION:6\\n#EXTINF:6,\\nsegment.ts\\n#EXT-X-ENDLIST\\n",
                ),
            )
            server.enqueue(MockResponse().setBody("redirected-video-segment"))
            val directory = temporary.newFolder()
            val entry = transferAndroidHlsDownload(
                downloadItem(server.url("/master.m3u8").toString(), id = "redirected-hls")
                    .copy(fileName = "redirected.m3u8", isHlsStream = true),
                directory,
            ) {}

            assertTrue(entry.isFile)
            assertEquals("/master.m3u8", server.takeRequest().path)
            assertEquals("/cdn/master.m3u8", server.takeRequest().path)
            assertEquals("/cdn/segment.ts", server.takeRequest().path)
            assertEquals(
                "redirected-video-segment",
                File(entry.parentFile, "video-segment-00000.ts").readText(),
            )
        }
    }

    @Test
    fun hlsFinalizationKeepsDownloadedSubtitleSidecarsBesideTheLocalPlaylist() {
        val directory = temporary.newFolder()
        val workDirectory = File(directory, "episode.m3u8.hls.part").apply { mkdirs() }
        File(workDirectory, "index.m3u8").writeText(
            "#EXTM3U\\n#EXTINF:6,\\nvideo-segment-00000.ts\\n#EXT-X-ENDLIST\\n",
        )
        val subtitleDirectory = File(workDirectory, "index.m3u8.subtitles").apply { mkdirs() }
        File(subtitleDirectory, "0.srt").writeText("1\\n00:00:00,000 --> 00:00:01,000\\nمرحبا\\n")

        val finalized = finalizeAndroidHlsDownloadPackage(
            partialEntry = File(workDirectory, "index.m3u8"),
            directory = directory,
            fileName = "episode.m3u8",
        )

        assertTrue(finalized.isFile)
        assertTrue(File(finalized.parentFile, "index.m3u8.subtitles/0.srt").readText().contains("مرحبا"))
    }

    @Test
    fun retryPolicyDistinguishesTransientAndPermanentFailures() {
        assertTrue(shouldRetryAndroidDownload(IOException("connection lost"), 0))
        assertTrue(shouldRetryAndroidDownload(DownloadHttpException(503), 0))
        assertTrue(shouldRetryAndroidDownload(DownloadHttpException(429), 0))
        assertFalse(shouldRetryAndroidDownload(UnsupportedDownloadResponseException("not a media file"), 0))
        assertFalse(shouldRetryAndroidDownload(DownloadHttpException(403), 0))
        assertFalse(shouldRetryAndroidDownload(IOException("connection lost"), 4))
    }
}

internal fun downloadItem(url: String = "https://example.com/video.mkv", id: String = "test-download") = DownloadItem(
    id = id,
    contentType = "movie",
    parentMetaId = "test-movie",
    parentMetaType = "movie",
    videoId = "test-movie",
    title = "Download test",
    streamTitle = "Test video",
    providerName = "Test",
    sourceUrl = url,
    sourceHeaders = mapOf("Authorization" to "Bearer test"),
    fileName = "video.mkv",
    status = DownloadStatus.Downloading,
    createdAtEpochMs = 1L,
    updatedAtEpochMs = 1L,
)
