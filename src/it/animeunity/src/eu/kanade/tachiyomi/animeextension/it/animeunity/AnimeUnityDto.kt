package eu.kanade.tachiyomi.animeextension.it.animeunity

import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
class AnimePageDto(
    @SerialName("current_page") private val currentPage: Int,
    @SerialName("last_page") private val lastPage: Int,
    private val data: List<AnimeDto>,
) {
    fun toAnimesPage() = AnimesPage(data.map { it.toSAnime() }, currentPage < lastPage)
}

@Serializable
class LatestPageDto(
    @SerialName("current_page") private val currentPage: Int,
    @SerialName("last_page") private val lastPage: Int,
    private val data: List<LatestVideoDto>,
) {
    @Serializable
    class LatestVideoDto(val episode: LatestEpisodeDto)

    @Serializable
    class LatestEpisodeDto(val anime: AnimeDto)

    fun toAnimesPage() = AnimesPage(
        data.map { it.episode.anime }.distinctBy { it.id }.map { it.toSAnime() },
        currentPage < lastPage,
    )
}

@Serializable
class AnimeDto(
    val id: Int,
    private val slug: String,
    private val title: String,
    private val images: Images? = null,
    private val plot: String? = null,
    private val type: String? = null,
    private val season: String? = null,
    private val year: Int? = null,
    private val score: String? = null,
    @SerialName("default_status") private val defaultStatus: String? = null,
    private val genres: List<Named> = emptyList(),
    private val studios: List<Named> = emptyList(),
) {
    @Serializable
    class Images(val poster: String? = null, val cover: String? = null)

    @Serializable
    class Named(val name: String)

    fun toSAnime() = SAnime.create().apply {
        title = this@AnimeDto.title
        url = "$id-$slug"
        thumbnail_url = images?.poster ?: images?.cover
    }

    fun toSAnimeDetails() = toSAnime().apply {
        status = when (defaultStatus) {
            "ongoing" -> SAnime.ONGOING
            "completed" -> SAnime.COMPLETED
            "dropped" -> SAnime.CANCELLED
            else -> SAnime.UNKNOWN
        }
        artist = studios.joinToString { it.name }
        genre = genres.joinToString { it.name }
        description = buildString {
            plot?.let(::append)
            type?.let { append("\n\nTipo: ${it.uppercase()}") }
            if (season != null || year != null) {
                append("\nStagione: ${listOfNotNull(season, year).joinToString(" ")}")
            }
            append("\nValutazione: ★${score ?: "-"}")
        }.trim()
    }
}

@Serializable
class InertiaDto<T>(val props: T)

@Serializable
class AnimeProps(
    val anime: AnimeDto,
    val loadedEpisodes: EpisodesDto,
)

@Serializable
class VideoProps(
    val episode: EpisodeDto,
    val video: VideoDto,
    val embedUrl: String,
)

@Serializable
class EpisodesDto(
    val episodes: List<EpisodeDto>,
    val start: Int,
    private val offset: Int,
    private val total: Int,
    @SerialName("tab_size") private val tabSize: Int,
) {
    /** First episode number of every page, [total] counts the numbers from [offset] on. */
    val pageStarts get() = offset until offset + total step tabSize
}

@Serializable
class EpisodeDto(
    val number: String,
    val videos: List<VideoDto> = emptyList(),
)

@Serializable
class VideoDto(
    val id: Int,
    val language: String,
)
