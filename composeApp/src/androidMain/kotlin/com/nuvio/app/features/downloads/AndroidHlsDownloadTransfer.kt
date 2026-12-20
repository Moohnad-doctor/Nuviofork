package com.nuvio.app.features.downloads

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

private const val HLS_MAX_PLAYLIST_BYTES = 4 * 1024 * 1024
private const val HLS_MAX_ASSET_BYTES = 128 * 1024 * 1024

private data class HlsByteRange(val offset: Long, val length: Long)
private data class HlsEncryption(val keyUrl: String, val iv: ByteArray?)
private data class HlsTextPlaylist(val url: String, val body: String)
private data class HlsResolvedPlaylists(
    val mediaUrl: String,
    val mediaBody: String,
    val audioUrl: String? = null,
    val audioBody: String? = null,
    val audioTag: String? = null,
    val streamTag: String? = null,
)

private class HlsProgress(
    initialBytes: Long,
    private val onProgress: (Long) -> Unit,
) {
    var bytes: Long = initialBytes
        private set

    fun add(value: Long) {
        bytes += value.coerceAtLeast(0L)
        onProgress(bytes)
    }
}

/**
 * Downloads a finite HLS VOD playlist into a self-contained local HLS package.
 * The returned file is the local entry playlist; media segments and optional
 * external audio playlists are stored beside it using relative references.
 */
internal suspend fun transferAndroidHlsDownload(
    item: DownloadItem,
    directory: File,
    client: OkHttpClient = downloadHttpClient,
    onProgress: (downloadedBytes: Long) -> Unit,
    deferFinalization: Boolean = false,
): File = withContext(Dispatchers.IO) {
    require(File(item.fileName).name == item.fileName && item.fileName.isNotBlank()) {
        "Invalid download filename"
    }
    check(directory.isDirectory || directory.mkdirs()) { "Cannot create downloads directory" }
    currentCoroutineContext().ensureActive()

    val workDirectory = File(directory, "${item.fileName}.hls.part")
    val finalDirectory = File(directory, "${item.fileName}.hls")
    val initialUrl = item.sourceUrl
    val headers = item.sourceHeaders

    val rootPlaylist = fetchHlsTextPlaylist(initialUrl, headers, client)
    val resolved = resolveHlsPlaylists(rootPlaylist.url, rootPlaylist.body, headers, client)
    val fingerprintInput = listOf(
        initialUrl,
        resolved.mediaUrl,
        resolved.mediaBody,
        resolved.audioUrl.orEmpty(),
        resolved.audioBody.orEmpty(),
    ).joinToString("\n")
    val fingerprint = MessageDigest.getInstance("SHA-256")
        .digest(fingerprintInput.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
    val fingerprintFile = File(workDirectory, ".source-sha256")

    val subtitleDirectory = File(workDirectory, "index.m3u8.subtitles")
    if (workDirectory.exists() && fingerprintFile.isFile && fingerprintFile.readText() != fingerprint) {
        workDirectory.listFiles().orEmpty()
            .filterNot { it == subtitleDirectory }
            .forEach { child ->
                check(child.deleteRecursively()) { "Could not reset an outdated HLS media segment" }
            }
    }
    check(workDirectory.isDirectory || workDirectory.mkdirs()) { "Cannot create HLS download package" }
    if (!fingerprintFile.exists() || fingerprintFile.readText() != fingerprint) {
        fingerprintFile.writeText(fingerprint)
    }

    workDirectory.walkTopDown()
        .filter { it.isFile && it.name.endsWith(".tmp") }
        .forEach(File::delete)

    val existingBytes = workDirectory.walkTopDown()
        .filter {
            it.isFile &&
                it.name != fingerprintFile.name &&
                !it.absolutePath.startsWith(subtitleDirectory.absolutePath + File.separator) &&
                !it.name.endsWith(".m3u8") &&
                !it.name.endsWith(".tmp")
        }
        .sumOf { it.length() }
    val progress = HlsProgress(existingBytes, onProgress)
    progress.add(0L)

    val mediaPlaylistName = if (resolved.audioUrl != null) "video.m3u8" else "index.m3u8"
    downloadHlsMediaPlaylist(
        playlistUrl = resolved.mediaUrl,
        body = resolved.mediaBody,
        headers = headers,
        client = client,
        workDirectory = workDirectory,
        playlistName = mediaPlaylistName,
        assetPrefix = "video",
        progress = progress,
    )

    if (resolved.audioUrl != null && resolved.audioBody != null) {
        downloadHlsMediaPlaylist(
            playlistUrl = resolved.audioUrl,
            body = resolved.audioBody,
            headers = headers,
            client = client,
            workDirectory = workDirectory,
            playlistName = "audio.m3u8",
            assetPrefix = "audio",
            progress = progress,
        )
        val audioTag = requireNotNull(resolved.audioTag)
            .replace(Regex("""GROUP-ID="[^"]*"""")) { """GROUP-ID="cineflow-audio"""" }
            .replace(Regex("""URI="[^"]*"""")) { """URI="audio.m3u8"""" }
        val streamTag = requireNotNull(resolved.streamTag)
            .replace(Regex("""AUDIO="[^"]*"""")) { """AUDIO="cineflow-audio"""" }
            .replace(Regex(""",SUBTITLES="[^"]*"""")) { "" }
        val version = resolved.mediaBody.lineSequence()
            .firstOrNull { it.startsWith("#EXT-X-VERSION:") }
            ?: "#EXT-X-VERSION:7"
        File(workDirectory, "index.m3u8").writeText(
            listOf("#EXTM3U", version, audioTag, streamTag, "video.m3u8", "").joinToString("\n"),
        )
    }

    currentCoroutineContext().ensureActive()
    val entry = File(workDirectory, "index.m3u8")
    check(entry.isFile && entry.length() > 0L) { "HLS download did not produce a playable playlist" }
    if (deferFinalization) {
        entry
    } else {
        finalizeAndroidHlsDownloadPackage(entry, directory, item.fileName)
    }
}

internal fun finalizeAndroidHlsDownloadPackage(
    partialEntry: File,
    directory: File,
    fileName: String,
): File {
    require(partialEntry.name == "index.m3u8")
    val workDirectory = partialEntry.parentFile
        ?: throw IOException("The HLS download package path is invalid.")
    val finalDirectory = File(directory, "$fileName.hls")
    if (finalDirectory.exists()) {
        check(finalDirectory.deleteRecursively()) { "Could not replace the previous HLS package" }
    }
    check(workDirectory.renameTo(finalDirectory)) { "Could not finalize the HLS download package" }
    return File(finalDirectory, "index.m3u8").also {
        check(it.isFile && it.length() > 0L) { "The finalized HLS playlist is missing." }
    }
}

private fun resolveHlsPlaylists(
    url: String,
    body: String,
    headers: Map<String, String>,
    client: OkHttpClient,
): HlsResolvedPlaylists {
    val lines = body.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
    if (lines.any { it.startsWith("#EXT-X-SESSION-KEY:", ignoreCase = true) }) {
        throw UnsupportedDownloadResponseException("HLS session-key encryption is not supported by offline downloads.")
    }
    val variants = mutableListOf<Pair<String, String>>()
    var pendingStreamTag: String? = null
    for (line in lines) {
        if (line.startsWith("#EXT-X-STREAM-INF:", ignoreCase = true)) {
            pendingStreamTag = line
        } else if (pendingStreamTag != null && !line.startsWith("#")) {
            variants += pendingStreamTag to resolveHlsUrl(url, line)
            pendingStreamTag = null
        }
    }
    if (variants.isEmpty()) {
        validateHlsMediaPlaylist(body)
        return HlsResolvedPlaylists(mediaUrl = url, mediaBody = body)
    }

    val selected = variants.maxByOrNull { (tag, _) ->
        hlsAttribute(tag, "BANDWIDTH")?.toLongOrNull() ?: 0L
    } ?: throw UnsupportedDownloadResponseException("No playable HLS quality variant was found.")
    val streamTag = selected.first
    val mediaUrl = selected.second
    val mediaPlaylist = fetchHlsTextPlaylist(mediaUrl, headers, client)
    val mediaBody = mediaPlaylist.body
    if (mediaBody.lineSequence().any { it.trimStart().startsWith("#EXT-X-STREAM-INF:") }) {
        throw UnsupportedDownloadResponseException("Nested HLS master playlists are not supported by this source.")
    }
    validateHlsMediaPlaylist(mediaBody)

    val audioGroup = hlsAttribute(streamTag, "AUDIO")
    val audioTag = if (audioGroup.isNullOrBlank()) null else lines
        .filter { it.startsWith("#EXT-X-MEDIA:", ignoreCase = true) }
        .filter { hlsAttribute(it, "TYPE").equals("AUDIO", ignoreCase = true) }
        .filter { hlsAttribute(it, "GROUP-ID") == audioGroup }
        .maxByOrNull { if (hlsAttribute(it, "DEFAULT").equals("YES", ignoreCase = true)) 2 else 1 }
    val audioUrl = audioTag?.let { tag ->
        hlsAttribute(tag, "URI")?.let { resolveHlsUrl(url, it) }
    }
    val audioPlaylist = audioUrl?.let { fetchHlsTextPlaylist(it, headers, client) }
    val audioBody = audioPlaylist?.body?.also(::validateHlsMediaPlaylist)

    return HlsResolvedPlaylists(
        mediaUrl = mediaPlaylist.url,
        mediaBody = mediaBody,
        audioUrl = audioPlaylist?.url,
        audioBody = audioBody,
        audioTag = audioTag?.takeIf { audioPlaylist != null },
        streamTag = streamTag.takeIf { audioUrl != null },
    )
}

private fun validateHlsMediaPlaylist(body: String) {
    if (!body.trimStart('\uFEFF').startsWith("#EXTM3U")) {
        throw UnsupportedDownloadResponseException("The selected source did not return a valid HLS playlist.")
    }
    if (body.lineSequence().none { it.trim() == "#EXT-X-ENDLIST" }) {
        throw UnsupportedDownloadResponseException("Live HLS streams cannot be saved for offline viewing.")
    }
    if (body.lineSequence().any {
            val line = it.trim()
            line.startsWith("#EXT-X-PART:") || line.startsWith("#EXT-X-PRELOAD-HINT:")
        }
    ) {
        throw UnsupportedDownloadResponseException("Low-latency HLS playlists are not supported.")
    }
}

private fun downloadHlsMediaPlaylist(
    playlistUrl: String,
    body: String,
    headers: Map<String, String>,
    client: OkHttpClient,
    workDirectory: File,
    playlistName: String,
    assetPrefix: String,
    progress: HlsProgress,
) {
    validateHlsMediaPlaylist(body)
    val lines = body.trimStart('\uFEFF').lineSequence().map(String::trim).toList()
    val output = mutableListOf<String>()
    val keyCache = mutableMapOf<String, ByteArray>()
    var encryption: HlsEncryption? = null
    var pendingRange: String? = null
    var previousRangeUrl: String? = null
    var previousRangeEnd = 0L
    var sequence = lines.firstOrNull { it.startsWith("#EXT-X-MEDIA-SEQUENCE:") }
        ?.substringAfter(':')?.trim()?.toLongOrNull() ?: 0L
    var segmentIndex = 0
    var emittedKeyNone = false

    for (line in lines) {
        if (line.isBlank()) {
            output += ""
            continue
        }
        when {
            line.startsWith("#EXT-X-KEY:", ignoreCase = true) -> {
                val method = hlsAttribute(line, "METHOD")?.uppercase()
                when (method) {
                    "NONE" -> encryption = null
                    "AES-128" -> {
                        val keyFormat = hlsAttribute(line, "KEYFORMAT")
                        if (!keyFormat.isNullOrBlank() && !keyFormat.equals("identity", ignoreCase = true)) {
                            throw UnsupportedDownloadResponseException("This HLS encryption key format is not supported.")
                        }
                        val keyUri = hlsAttribute(line, "URI")
                            ?: throw UnsupportedDownloadResponseException("The HLS encryption key URL is missing.")
                        val keyUrl = resolveHlsUrl(playlistUrl, keyUri)
                        val keyBytes = keyCache.getOrPut(keyUrl) { fetchHlsBytes(keyUrl, headers, client) }
                        if (keyBytes.size != 16) {
                            throw UnsupportedDownloadResponseException("The HLS AES-128 key has an invalid size.")
                        }
                        encryption = HlsEncryption(keyUrl, hlsAttribute(line, "IV")?.let(::parseHlsIv))
                    }
                    else -> throw UnsupportedDownloadResponseException("This HLS stream uses unsupported DRM or encryption.")
                }
                if (encryption == null) {
                    if (emittedKeyNone) output += "#EXT-X-KEY:METHOD=NONE"
                } else if (!emittedKeyNone) {
                    output += "#EXT-X-KEY:METHOD=NONE"
                    emittedKeyNone = true
                }
            }
            line.startsWith("#EXT-X-MAP:", ignoreCase = true) -> {
                val mapUri = hlsAttribute(line, "URI")
                    ?: throw UnsupportedDownloadResponseException("The HLS initialization segment URL is missing.")
                val mapUrl = resolveHlsUrl(playlistUrl, mapUri)
                val range = hlsAttribute(line, "BYTERANGE")?.let { parseHlsByteRange(it, mapUrl, previousRangeUrl, previousRangeEnd) }
                val outputName = "${assetPrefix}-init.${hlsExtension(mapUrl, "mp4")}"
                if (!File(workDirectory, outputName).isFile) {
                    val bytes = fetchHlsBytes(mapUrl, headers, client, range)
                    val decoded = encryption?.let { decryptHlsAes128(bytes, keyCache.getValue(it.keyUrl), it.iv ?: sequenceIv(sequence)) } ?: bytes
                    writeHlsAsset(workDirectory, outputName, decoded, progress)
                }
                previousRangeUrl = mapUrl
                range?.let { previousRangeEnd = it.offset + it.length }
                output += line
                    .replace(Regex("""URI="[^"]*"""")) { """URI="$outputName"""" }
                    .replace(Regex(""",?BYTERANGE="[^"]*"""")) { "" }
            }
            line.startsWith("#EXT-X-BYTERANGE:", ignoreCase = true) -> {
                pendingRange = line.substringAfter(':').trim()
            }
            line.startsWith("#EXT-X-STREAM-INF:", ignoreCase = true) -> {
                throw UnsupportedDownloadResponseException("Unexpected nested HLS master playlist.")
            }
            line.startsWith("#") -> output += line
            else -> {
                val segmentUrl = resolveHlsUrl(playlistUrl, line)
                val range = pendingRange?.let { parseHlsByteRange(it, segmentUrl, previousRangeUrl, previousRangeEnd) }
                val extension = hlsExtension(segmentUrl, "ts")
                val outputName = "${assetPrefix}-segment-${segmentIndex.toString().padStart(5, '0')}.$extension"
                if (!File(workDirectory, outputName).isFile) {
                    val bytes = fetchHlsBytes(segmentUrl, headers, client, range)
                    if (encryption == null && looksLikePlaylistOrErrorDocument(bytes, minOf(bytes.size, 512))) {
                        throw UnsupportedDownloadResponseException(
                            "An HLS media segment returned a playlist or web page instead of video data.",
                        )
                    }
                    val decoded = encryption?.let { current ->
                        val key = keyCache.getValue(current.keyUrl)
                        decryptHlsAes128(bytes, key, current.iv ?: sequenceIv(sequence))
                    } ?: bytes
                    writeHlsAsset(workDirectory, outputName, decoded, progress)
                }
                previousRangeUrl = segmentUrl
                if (range != null) previousRangeEnd = range.offset + range.length
                output += outputName
                pendingRange = null
                segmentIndex++
                sequence++
            }
        }
    }

    if (segmentIndex == 0) {
        throw UnsupportedDownloadResponseException("The HLS playlist contains no downloadable media segments.")
    }
    File(workDirectory, playlistName).writeText(output.joinToString("\n") + "\n")
}

private fun writeHlsAsset(
    directory: File,
    name: String,
    bytes: ByteArray,
    progress: HlsProgress,
) {
    val destination = File(directory, name)
    if (destination.isFile && destination.length() == bytes.size.toLong()) return
    val partial = File(directory, "$name.tmp")
    try {
        FileOutputStream(partial, false).use { output ->
            output.write(bytes)
            output.fd.sync()
        }
        if (destination.exists()) destination.delete()
        check(partial.renameTo(destination)) { "Could not save an HLS media segment" }
        progress.add(bytes.size.toLong())
    } finally {
        if (partial.exists()) partial.delete()
    }
}

private fun fetchHlsTextPlaylist(
    url: String,
    headers: Map<String, String>,
    client: OkHttpClient,
): HlsTextPlaylist {
    var effectiveUrl = url
    val bytes = fetchHlsBytes(
        url = url,
        headers = headers,
        client = client,
        maxBytes = HLS_MAX_PLAYLIST_BYTES,
        onFinalUrl = { effectiveUrl = it },
    )
    val text = bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF").trim()
    if (!text.startsWith("#EXTM3U")) {
        throw UnsupportedDownloadResponseException("The selected source returned a web page instead of an HLS playlist.")
    }
    return HlsTextPlaylist(url = effectiveUrl, body = text)
}

private fun fetchHlsBytes(
    url: String,
    headers: Map<String, String>,
    client: OkHttpClient,
    range: HlsByteRange? = null,
    maxBytes: Int = HLS_MAX_ASSET_BYTES,
    onFinalUrl: ((String) -> Unit)? = null,
): ByteArray {
    val request = Request.Builder().url(url).apply {
        headers.forEach { (key, value) ->
            if (!key.equals("Range", true) && !key.equals("Accept-Encoding", true)) header(key, value)
        }
        header("Accept-Encoding", "identity")
        range?.let { header("Range", "bytes=${it.offset}-${it.offset + it.length - 1L}") }
    }.build()
    client.newCall(request).execute().use { response ->
        if (!response.isSuccessful) throw DownloadHttpException(response.code)
        onFinalUrl?.invoke(response.request.url.toString())
        val body = response.body ?: throw IOException("The HLS response is empty.")
        val declaredLength = body.contentLength()
        if (declaredLength > maxBytes) {
            throw UnsupportedDownloadResponseException("An HLS resource exceeded the supported size limit.")
        }
        val bytes = ByteArrayOutputStream().use { buffer ->
            body.byteStream().use { input ->
                val chunk = ByteArray(64 * 1024)
                var total = 0
                while (true) {
                    val count = input.read(chunk)
                    if (count < 0) break
                    total += count
                    if (total > maxBytes) {
                        throw UnsupportedDownloadResponseException("An HLS resource exceeded the supported size limit.")
                    }
                    buffer.write(chunk, 0, count)
                }
            }
            buffer.toByteArray()
        }
        if (range == null) return bytes
        if (response.code == 206) {
            val contentRange = response.header("Content-Range")
                ?: throw IOException("The HLS server omitted its byte-range response header.")
            val match = Regex("bytes (\\\\d+)-(\\\\d+)/(?:\\\\d+|\\\\*)")
                .matchEntire(contentRange.trim())
                ?: throw IOException("The HLS server returned an invalid byte range.")
            val start = match.groupValues[1].toLongOrNull()
                ?: throw IOException("The HLS server returned an invalid byte range.")
            val end = match.groupValues[2].toLongOrNull()
                ?: throw IOException("The HLS server returned an invalid byte range.")
            if (
                start != range.offset ||
                end < start ||
                end - start + 1L != range.length ||
                bytes.size.toLong() != range.length
            ) {
                throw IOException("The HLS server returned a mismatched byte range.")
            }
            return bytes
        }
        val endExclusive = range.offset + range.length
        if (endExclusive > bytes.size.toLong()) throw IOException("The HLS server ignored a byte range.")
        return bytes.copyOfRange(range.offset.toInt(), endExclusive.toInt())
    }
}

private fun decryptHlsAes128(bytes: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
    if (iv.size != 16) throw UnsupportedDownloadResponseException("The HLS encryption IV is invalid.")
    return try {
        Cipher.getInstance("AES/CBC/PKCS5Padding").run {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            doFinal(bytes)
        }
    } catch (error: Exception) {
        throw UnsupportedDownloadResponseException("An HLS AES-128 segment could not be decrypted.")
    }
}

private fun sequenceIv(sequence: Long): ByteArray =
    ByteBuffer.allocate(16).putLong(0L).putLong(sequence).array()

private fun parseHlsIv(value: String): ByteArray {
    val hex = value.trim().removePrefix("0x").removePrefix("0X")
    if (hex.isEmpty() || hex.length > 32 || hex.any { it.digitToIntOrNull(16) == null }) {
        throw UnsupportedDownloadResponseException("The HLS encryption IV is invalid.")
    }
    val padded = hex.padStart(32, '0')
    return ByteArray(16) { index ->
        padded.substring(index * 2, index * 2 + 2).toInt(16).toByte()
    }
}

private fun parseHlsByteRange(
    value: String,
    url: String,
    previousUrl: String?,
    previousEnd: Long,
): HlsByteRange {
    val parts = value.trim().split('@', limit = 2)
    val length = parts.firstOrNull()?.toLongOrNull()
        ?: throw UnsupportedDownloadResponseException("An HLS byte range is invalid.")
    val offset = parts.getOrNull(1)?.toLongOrNull() ?: if (url == previousUrl) previousEnd else 0L
    if (length <= 0L || offset < 0L) throw UnsupportedDownloadResponseException("An HLS byte range is invalid.")
    return HlsByteRange(offset, length)
}

private fun resolveHlsUrl(baseUrl: String, value: String): String {
    val trimmed = value.trim().removeSurrounding("\"")
    return try {
        val base = URI(baseUrl)
        val resolved = base.resolve(trimmed)
        val sameAuthority = resolved.rawAuthority?.equals(base.rawAuthority, ignoreCase = true) == true
        val inheritsQuery = sameAuthority &&
            resolved.rawQuery.isNullOrBlank() &&
            base.rawQuery != null &&
            !trimmed.startsWith("http://", true) &&
            !trimmed.startsWith("https://", true)
        val normalized = if (inheritsQuery) {
            buildString {
                append(resolved.toString().substringBefore('#'))
                append('?')
                append(base.rawQuery)
                resolved.rawFragment?.let { append('#').append(it) }
            }
        } else {
            resolved.toString()
        }
        normalized.takeIf {
            it.startsWith("http://", true) || it.startsWith("https://", true)
        } ?: throw UnsupportedDownloadResponseException("An HLS playlist contained an unsupported media URL.")
    } catch (error: UnsupportedDownloadResponseException) {
        throw error
    } catch (_: Exception) {
        throw UnsupportedDownloadResponseException("An HLS playlist contained an invalid media URL.")
    }
}

private fun hlsAttribute(line: String, name: String): String? {
    val pattern = Regex("""(?:^|[:,])\s*${Regex.escape(name)}=(?:"([^"]*)"|([^,]*))""", RegexOption.IGNORE_CASE)
    val match = pattern.find(line) ?: return null
    return (match.groups[1]?.value ?: match.groups[2]?.value)?.trim()
}

private fun hlsExtension(url: String, fallback: String): String {
    val path = url.substringBefore('?').substringBefore('#')
    val extension = path.substringAfterLast('.', "").lowercase()
    return extension.takeIf { it.length in 2..5 && it.all(Char::isLetterOrDigit) } ?: fallback
}
