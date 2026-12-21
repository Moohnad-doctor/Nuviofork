package com.nuvio.app.features.downloads

import com.nuvio.app.features.p2p.P2pStreamRequest
import com.nuvio.app.features.p2p.P2pStreamingEngine
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request

private val p2pDownloadHttpClient = OkHttpClient.Builder()
    .connectTimeout(20, TimeUnit.SECONDS)
    .readTimeout(0, TimeUnit.MILLISECONDS)
    .callTimeout(0, TimeUnit.MILLISECONDS)
    .build()

private fun parseP2pContentRange(header: String?): Pair<Long, Long>? {
    val value = header?.trim()?.takeIf { it.startsWith("bytes ", ignoreCase = true) }
        ?.substringAfter(' ')
        ?: return null
    val total = value.substringAfter('/', "").toLongOrNull() ?: return null
    val range = value.substringBefore('/').split('-', limit = 2)
    val start = range.firstOrNull()?.toLongOrNull() ?: return null
    return start to total
}

internal suspend fun transferAndroidP2pDownload(
    item: DownloadItem,
    directory: File,
    onHeaders: (totalBytes: Long?) -> Unit,
    onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
): File = coroutineScope {
    val infoHash = item.torrentInfoHash?.takeIf { it.isNotBlank() }
        ?: throw IOException("The torrent info hash is missing")
    val route = P2pStreamingEngine.prepareDownload(
        P2pStreamRequest(
            infoHash = infoHash,
            fileIdx = item.torrentFileIndex,
            filename = item.torrentFilename,
            trackers = item.torrentTrackers,
        ),
    )
    val activeCall = AtomicReference<Call?>()
    val transfer = async(Dispatchers.IO) {
        try {
            check(directory.isDirectory || directory.mkdirs()) {
                "Cannot create downloads directory"
            }
            require(File(item.fileName).name == item.fileName && item.fileName.isNotBlank())
            val partial = File(directory, "${item.fileName}.part")
            var offset = partial.takeIf(File::isFile)?.length() ?: 0L
            val fileSize = route.torrentFileSize.takeIf { it > 0L } ?: route.stream.fileSize.takeIf { it > 0L }
            if (fileSize != null && offset > fileSize) {
                partial.delete()
                offset = 0L
            }
            var restarted = false

            while (true) {
                ensureActive()
                val request = Request.Builder()
                    .url(route.stream.url)
                    .header("Accept-Encoding", "identity")
                    .apply {
                        if (offset > 0L) header("Range", "bytes=$offset-")
                    }
                    .build()
                val call = p2pDownloadHttpClient.newCall(request)
                activeCall.set(call)
                ensureActive()
                call.execute().use { response ->
                    if ((response.code == 416 || (offset > 0L && response.code == 200)) && !restarted) {
                        partial.delete()
                        offset = 0L
                        restarted = true
                        return@use
                    }
                    if (!response.isSuccessful) throw IOException("P2P source returned HTTP ${response.code}")
                    val range = parseP2pContentRange(response.header("Content-Range"))
                    val resumed = response.code == 206
                    if (resumed && (range == null || range.first != offset)) {
                        if (!restarted) {
                            partial.delete()
                            offset = 0L
                            restarted = true
                            return@use
                        }
                        throw IOException("Torrent engine returned an invalid file range")
                    }
                    val startingBytes = if (resumed) offset else 0L
                    val body = response.body ?: throw IOException("Torrent stream returned an empty response")
                    val totalBytes = range?.second ?: fileSize ?: body.contentLength().takeIf { it >= 0L }
                    onHeaders(totalBytes)
                    var downloaded = startingBytes
                    onProgress(downloaded, totalBytes)
                    body.byteStream().use { input ->
                        FileOutputStream(partial, resumed && offset > 0L).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                ensureActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                if (count == 0) continue
                                output.write(buffer, 0, count)
                                downloaded += count
                                onProgress(downloaded, totalBytes)
                            }
                            output.fd.sync()
                        }
                    }
                    ensureActive()
                    if (totalBytes != null && downloaded != totalBytes) {
                        throw IOException("Torrent download ended before all bytes were received")
                    }
                    if (downloaded <= 0L) throw IOException("Torrent file was empty")
                    return@async partial
                }
            }
            @Suppress("UNREACHABLE_CODE")
            partial
        } catch (error: Exception) {
            ensureActive()
            throw error
        }
    }

    try {
        transfer.await()
    } finally {
        activeCall.get()?.cancel()
        withContext(NonCancellable + Dispatchers.IO) {
            P2pStreamingEngine.stopDownload(route)
        }
    }
}
