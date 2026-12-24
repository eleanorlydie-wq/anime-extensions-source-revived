package eu.kanade.tachiyomi.animeextension.ar.arabseed

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
class WatchServerDto(
    val server: String? = null,
)

@Serializable
class SeasonEpisodesDto(
    val html: String = "",
    @SerialName("hasmore") val hasMore: Boolean = false,
)
