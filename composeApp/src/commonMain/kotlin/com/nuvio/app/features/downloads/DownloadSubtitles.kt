package com.nuvio.app.features.downloads

import com.nuvio.app.features.addons.httpGetTextWithHeaders
import com.nuvio.app.features.autosync.AutoSyncPreferencesRepository
import com.nuvio.app.features.autosync.AutoSyncSubtitleCandidate
import com.nuvio.app.features.autosync.AutoSyncSubtitleTextRetimer
import com.nuvio.app.features.autosync.AutomaticSubtitleSync
import com.nuvio.app.features.autosync.autoSyncCpuDispatcher
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.player.PlayerSubtitleCueParser
import com.nuvio.app.features.player.SubtitleLanguageMatching
import com.nuvio.app.features.player.loadAddonSubtitles
import com.nuvio.app.features.streams.StreamSubtitle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal object DownloadSubtitles {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun prepare(
        item: DownloadItem,
        localVideoUri: String,
        synchronizeAgainstSource: Boolean = false,
    ): Unit = withContext(Dispatchers.Default) {
        val storage = DownloadSubtitleStorage(localVideoUri)
        val manifest = readManifest(storage)
        val saved = manifest.tracks.filter { storage.localFileUri(it.fileName) != null }.toMutableList()
        if (manifest.complete && saved.size == manifest.tracks.size) return@withContext
        var nextFileIndex = (saved.maxOfOrNull { it.fileName.substringBefore('.').toIntOrNull() ?: -1 } ?: -1) + 1
        val addonSubtitles = loadAddonSubtitles(item.subtitleRequests).map {
            StreamSubtitle(url = it.url, language = it.language, name = it.display)
        }
        val pending = (item.sourceSubtitles + addonSubtitles)
            .distinctBy { it.url }
            .filter { subtitle ->
                (subtitle.url.startsWith("https://", true) || subtitle.url.startsWith("http://", true)) &&
                    saved.none { it.sourceUrl == subtitle.url }
            }
        val downloaded = linkedMapOf<String, Pair<StreamSubtitle, String>>()
        for (batch in pending.chunked(4)) {
            val fetched = coroutineScope {
                batch.map { subtitle ->
                    async {
                        val body = try {
                            withTimeoutOrNull(15_000L) {
                                httpGetTextWithHeaders(subtitle.url, subtitle.headers.orEmpty())
                            }?.takeIf { it.isNotBlank() && PlayerSubtitleCueParser.parse(it, subtitle.url).isNotEmpty() }
                        } catch (error: Exception) {
                            if (error is CancellationException) throw error
                            null
                        }
                        subtitle to body
                    }
                }.awaitAll()
            }
            for ((subtitle, body) in fetched) {
                currentCoroutineContext().ensureActive()
                if (body != null) downloaded[subtitle.url] = subtitle to body
            }
        }

        // Offline video URLs are local files at playback time, so the live player cannot run
        // AutoSync against the original remote stream. Align the preferred downloaded subtitle
        // against the source's indexed embedded timing now, before the video is saved locally.
        if (synchronizeAgainstSource && downloaded.isNotEmpty()) {
            val preferredLanguage = runCatching {
                PlayerSettingsRepository.ensureLoaded()
                PlayerSettingsRepository.uiState.value.preferredSubtitleLanguage
            }.getOrDefault("none")
            val preferred = downloaded.values.firstOrNull { (subtitle, _) ->
                preferredLanguage.isNotBlank() &&
                    !preferredLanguage.equals("none", ignoreCase = true) &&
                    SubtitleLanguageMatching.matchesLanguageCode(subtitle.language, preferredLanguage)
            } ?: downloaded.values.first()
            val (subtitle, body) = preferred
            val synchronizedBody = runCatching {
                synchronizeForOffline(item, subtitle, body, downloaded.values.map { it.first })
            }.onFailure { error ->
                if (error is CancellationException) throw error
            }.getOrNull()
            if (synchronizedBody != null) {
                downloaded[subtitle.url] = subtitle to synchronizedBody
            }
        }

        for ((subtitle, body) in downloaded.values) {
            currentCoroutineContext().ensureActive()
            val extension = PlayerSubtitleCueParser.fileExtension(body, subtitle.url)
            val fileName = "${nextFileIndex++}.$extension"
            try {
                storage.write(fileName, body)
                saved += DownloadedSubtitle(subtitle.url, fileName, subtitle.language, subtitle.name)
                storage.write("manifest.json", json.encodeToString(SubtitleManifest(tracks = saved.toList())))
            } catch (error: Exception) {
                if (error is CancellationException) throw error
            }
        }
        currentCoroutineContext().ensureActive()
        runCatching {
            storage.write("manifest.json", json.encodeToString(SubtitleManifest(complete = true, tracks = saved)))
        }
        Unit
    }

    private suspend fun synchronizeForOffline(
        item: DownloadItem,
        selected: StreamSubtitle,
        body: String,
        candidates: List<StreamSubtitle>,
    ): String? {
        AutoSyncPreferencesRepository.ensureLoaded()
        if (!AutoSyncPreferencesRepository.preferredSubtitleAutoSyncOnStart.value) return null
        if (
            !item.sourceUrl.startsWith("https://", ignoreCase = true) &&
            !item.sourceUrl.startsWith("http://", ignoreCase = true)
        ) return null

        val autoSyncCandidates = candidates.map { subtitle ->
            AutoSyncSubtitleCandidate(
                url = subtitle.url,
                language = subtitle.language,
                name = subtitle.name,
            )
        }
        val resolved = withTimeoutOrNull(20_000L) {
            AutomaticSubtitleSync.findTimelineRetime(
                sourceKey = item.sourceUrl,
                sourceHeaders = item.sourceHeaders,
                selectedSubtitleUrl = selected.url,
                selectedSubtitleHeaders = selected.headers.orEmpty(),
                selectedSubtitleBodyDeferred = CompletableDeferred(body),
                preferredLanguage = selected.language,
                alternativeSubtitles = autoSyncCandidates,
                // A background download must never borrow live cues from another video.
                allowLiveReference = false,
            )
        } ?: return null

        val retimeBody = resolved.subtitleBody ?: if (resolved.subtitleUrl == selected.url) {
            body
        } else {
            val alternativeHeaders = candidates
                .firstOrNull { it.url == resolved.subtitleUrl }
                ?.headers
                .orEmpty()
                .ifEmpty { resolved.subtitleHeaders }
            AutomaticSubtitleSync.downloadSubtitleBody(
                url = resolved.subtitleUrl,
                headers = alternativeHeaders,
                languageHint = selected.language,
            )
        }
        return withContext(autoSyncCpuDispatcher) {
            AutoSyncSubtitleTextRetimer.retime(retimeBody, resolved.timeline)
        }
    }

    fun localSubtitles(localVideoUri: String): List<StreamSubtitle> {
        if (!localVideoUri.startsWith("file:")) return emptyList()
        val storage = DownloadSubtitleStorage(localVideoUri)
        return readManifest(storage).tracks.mapNotNull { track ->
            val uri = storage.localFileUri(track.fileName) ?: return@mapNotNull null
            StreamSubtitle(url = uri, language = track.language, name = track.name)
        }
    }

    private fun readManifest(storage: DownloadSubtitleStorage): SubtitleManifest =
        runCatching {
            storage.read("manifest.json")?.let { json.decodeFromString<SubtitleManifest>(it) }
        }.getOrNull() ?: SubtitleManifest()
}

@Serializable
private data class SubtitleManifest(
    val complete: Boolean = false,
    val tracks: List<DownloadedSubtitle> = emptyList(),
)

@Serializable
private data class DownloadedSubtitle(
    val sourceUrl: String,
    val fileName: String,
    val language: String,
    val name: String? = null,
)

internal expect class DownloadSubtitleStorage(localVideoUri: String) {
    fun read(fileName: String): String?
    fun write(fileName: String, text: String)
    fun localFileUri(fileName: String): String?
    fun remove()
}
