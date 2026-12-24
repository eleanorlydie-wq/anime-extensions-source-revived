package eu.kanade.tachiyomi.animeextension.en.anikage

import kotlinx.serialization.Serializable

const val PROXY_URL = "https://og.bakayaro.live"

@Serializable
data class CoverImage(
    val medium: String? = null,
    val large: String? = null,
    val extraLarge: String? = null,
) {
    fun best(): String? = extraLarge ?: large ?: medium
}

@Serializable
data class Title(
    val romaji: String? = null,
    val english: String? = null,
    val native: String? = null,
)

@Serializable
data class Result(
    val slug: String,
    val title: Title,
    val coverImage: CoverImage? = null,
    val status: String? = null,
    val genres: List<String>? = null,
)

@Serializable
data class AnikageResponse(
    val hasNext: Boolean = false,
    val data: List<Result> = emptyList(),
)

@Serializable
data class DetailsResponse(val anime: Details)

@Serializable
data class Details(
    val title: Title,
    val coverImage: CoverImage? = null,
    val description: String? = null,
    val status: String? = null,
    val genres: List<String>? = null,
    val studios: List<Studio>? = null,
)

@Serializable
data class Studio(
    val name: String,
    val isAnimationStudio: Boolean = false,
)

// The per-anime episode list endpoint now wraps the array in an object
// instead of returning a bare JSON array, and episodes no longer carry an
// "id"/"updatedAt" (the fields were renamed/dropped server-side).
@Serializable
data class EpisodeListResponse(
    val total: Int? = null,
    val episodes: List<EpisodeResult> = emptyList(),
)

@Serializable
data class EpisodeResult(
    val number: Int,
    val title: String? = null,
    val description: String? = null,
    val image: String? = null,
    val airDate: String? = null,
    val isFiller: Boolean = false,
    val rating: Float? = null,
)

@Serializable
data class ServersResponse(val servers: List<Server> = emptyList())

@Serializable
data class Server(
    val providerId: String,
    val subTypes: List<String> = emptyList(),
    val embed: Boolean = false,
)

// "headers" is now an object (not a string) and "embeds"/"stale" are no
// longer always present; none of these three are consumed anywhere in this
// source, so they are dropped rather than fought with type-wise.
@Serializable
data class EpisodeSource(
    val sources: List<SourceData> = emptyList(),
    val subtitles: List<SubtitleData> = emptyList(),
)

@Serializable
data class SourceData(
    val url: String,
    val quality: String,
    val isM3U8: Boolean? = null,
    val type: String? = null, // softsub, only present on some providers
) {
    fun episodeSourceUrl(): String = listOfNotNull(
        PROXY_URL,
        if (isM3U8 == true) "m3u8" else "stream",
        url,
    ).joinToString("/")
}

@Serializable
data class SubtitleData(
    val file: String,
    val label: String? = null,
    val kind: String? = null,
)
