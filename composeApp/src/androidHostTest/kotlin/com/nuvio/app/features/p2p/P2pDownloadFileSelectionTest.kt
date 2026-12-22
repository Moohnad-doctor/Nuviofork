package com.nuvio.app.features.p2p

import com.nuvio.engine.NuvioTorrentFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class P2pDownloadFileSelectionTest {
    private val files = listOf(
        NuvioTorrentFile(0, 0L, 12_000L, "Show/sample.mkv", false),
        NuvioTorrentFile(1, 12_000L, 850_000_000L, "Show/episode-01.mp4", false),
        NuvioTorrentFile(2, 850_012_000L, 1_700_000_000L, "Show/episode-02.mkv", false),
        NuvioTorrentFile(3, 2_550_012_000L, 5_000L, "Show/readme.txt", false),
    )

    @Test
    fun explicitFileIndexIsRespected() {
        assertEquals(1, selectP2pDownloadFile(files, 1, null).index)
    }

    @Test
    fun invalidFileIndexFallsBackToFilenameHint() {
        assertEquals(
            1,
            selectP2pDownloadFile(files, 99, "episode-01.mp4").index,
        )
    }

    @Test
    fun filenameHintWinsOverLargestVideo() {
        assertEquals(1, selectP2pDownloadFile(files, null, "episode-01.mp4").index)
    }

    @Test
    fun largestVideoIsSelectedWhenNoIndexOrHintExists() {
        assertEquals(2, selectP2pDownloadFile(files, null, null).index)
    }

    @Test
    fun unsupportedTorrentFilesAreRejected() {
        assertFailsWith<P2pStreamingException> {
            selectP2pDownloadFile(
                listOf(NuvioTorrentFile(0, 0L, 1_000L, "readme.txt", false)),
                null,
                null,
            )
        }
    }
}
