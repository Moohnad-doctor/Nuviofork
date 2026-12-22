package com.nuvio.app.features.autosync

internal data class AutoSyncSubtitleCandidate(
    val url: String,
    val language: String,
    val name: String? = null,
)

/**
 * Optional Android AutoSync capability layered beside PlayerEngineController.
 * Other platforms do not need to implement it.
 */
internal interface AutoSyncPlayerController {
    fun cancelForManualSubtitleDelay()
    fun setAutoSyncSubtitleCandidates(candidates: List<AutoSyncSubtitleCandidate>)
    fun setSubtitleUriWithAutoSync(url: String)
    fun setSubtitleUriWithAutoSync(url: String, languageHint: String?) =
        setSubtitleUriWithAutoSync(url)
    fun setSubtitleUriWithSelectedAutoSync(url: String)
    fun setSubtitleUriWithSelectedAutoSync(url: String, languageHint: String?) =
        setSubtitleUriWithSelectedAutoSync(url)

    /** A selection restored from an earlier episode: keep it if it fits, else search others. */
    fun setSubtitleUriWithRestoredAutoSync(url: String)
    fun setSubtitleUriWithRestoredAutoSync(url: String, languageHint: String?) =
        setSubtitleUriWithRestoredAutoSync(url)
    fun setAutoSyncAppliedListener(
        listener: ((subtitleUrl: String, delayMs: Int) -> Unit)?,
    )
}
