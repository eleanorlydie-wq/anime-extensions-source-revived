package eu.kanade.tachiyomi.animeextension.sr.animebalkan

import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import keiyoushi.utils.tryParse
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.text.SimpleDateFormat

@Serializable
class CatalogDto(
    private val data: List<AnimeDto>,
    private val pagination: PaginationDto,
) {
    fun toAnimesPage(baseUrl: String) = AnimesPage(
        data.map { it.toSAnime(baseUrl) },
        pagination.page < pagination.totalPages,
    )
}

@Serializable
class PaginationDto(
    val page: Int,
    val totalPages: Int,
)

@Serializable
class AnimeDto(
    val slug: String,
    private val title: String,
    private val japaneseTitle: String? = null,
    private val synonyms: String? = null,
    private val synopsis: String? = null,
    private val poster: String? = null,
    private val type: String? = null,
    private val status: String? = null,
    private val studio: String? = null,
    private val genres: List<GenreDto> = emptyList(),
    val episodes: List<EpisodeDto> = emptyList(),
) {
    fun toSAnime(baseUrl: String): SAnime = SAnime.create().also {
        it.url = "/anime/$slug/"
        it.title = title
        it.thumbnail_url = poster?.let { url -> if (url.startsWith("/")) baseUrl + url else url }
        it.genre = genres.joinToString { genre -> genre.name }
        it.artist = studio
        it.status = when (status?.lowercase()) {
            "ongoing", "publishing", "currently airing" -> SAnime.ONGOING
            "completed", "finished airing" -> SAnime.COMPLETED
            "hiatus" -> SAnime.ON_HIATUS
            else -> SAnime.UNKNOWN
        }
        it.description = listOfNotNull(
            synopsis?.takeIf(String::isNotBlank)?.plus("\n"),
            type?.takeIf(String::isNotBlank)?.let { value -> "Tip: $value" },
            japaneseTitle?.takeIf(String::isNotBlank)?.let { value -> "Japanski naziv: $value" },
            synonyms?.takeIf(String::isNotBlank)?.let { value -> "Drugi nazivi: $value" },
        ).joinToString("\n")
    }
}

@Serializable
class GenreDto(val name: String)

@Serializable
class EpisodeDto(
    val id: Int,
    val slug: String,
    @SerialName("episode_number") private val number: Float,
    private val title: String? = null,
    @SerialName("created_at") private val date: String? = null,
) {
    fun toSEpisode(animeSlug: String, dateFormatter: SimpleDateFormat): SEpisode = SEpisode.create().also {
        // Same address as on the old site. The anime is only added where the episode does not name it
        it.url = if (animeSlugOf(slug) == animeSlug) "/$slug/" else "/$slug/?anime=$animeSlug"
        it.name = title?.takeIf(String::isNotBlank) ?: "Epizoda ${number.toString().removeSuffix(".0")}"
        it.episode_number = number
        it.date_upload = dateFormatter.tryParse(date)
    }
}

@Serializable
class EpisodePageDto(val servers: List<ServerDto> = emptyList())

@Serializable
class ServerDto(
    @SerialName("server_name") val name: String,
    @SerialName("embed_url") private val embedUrl: String,
) {
    val url get() = if (embedUrl.startsWith("//")) "https:$embedUrl" else embedUrl
}

private val EPISODE_SUFFIX = Regex("(-sezona-\\d+)?-epizoda.*$")

// "bleach-epizoda-366" and "bleach-sezona-2-epizoda-18" both belong to "bleach"
internal fun animeSlugOf(episodeSlug: String) = episodeSlug.replace(EPISODE_SUFFIX, "")
