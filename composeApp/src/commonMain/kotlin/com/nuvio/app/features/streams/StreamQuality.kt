package com.nuvio.app.features.streams

private val resolution4kPattern = Regex(
    """(?i)(?:\b2160p?\b|\b4k\b|\buhd\b|\b(?:3840|4096)\s*[x×]\s*2160\b)""",
)
private val resolution1440Pattern = Regex("""(?i)(?:\b1440p?\b|\bqhd\b)""")
private val resolution2kPattern = Regex("""(?i)\b2k\b""")
private val resolution1080Pattern = Regex("""(?i)\b1080p?\b""")
private val resolution720Pattern = Regex("""(?i)\b720p?\b""")
private val resolution480Pattern = Regex("""(?i)\b480p?\b""")

/**
 * A compact, source-derived quality hint. It does not claim a stream's actual encoded
 * resolution when the provider omitted resolution metadata.
 */
internal fun StreamItem.qualityBadgeLabel(): String? {
    val parsed = clientResolve?.stream?.raw?.parsed
    val source = listOfNotNull(
        parsed?.resolution,
        parsed?.quality,
        parsed?.rawTitle,
        parsed?.parsedTitle,
        clientResolve?.filename,
        clientResolve?.torrentName,
        behaviorHints.filename,
        name,
        title,
        description,
    ).joinToString(" ")

    return when {
        resolution4kPattern.containsMatchIn(source) -> "4K"
        resolution1440Pattern.containsMatchIn(source) -> "1440p"
        resolution2kPattern.containsMatchIn(source) -> "2K"
        resolution1080Pattern.containsMatchIn(source) -> "1080p"
        resolution720Pattern.containsMatchIn(source) -> "720p"
        resolution480Pattern.containsMatchIn(source) -> "480p"
        else -> null
    }
}
