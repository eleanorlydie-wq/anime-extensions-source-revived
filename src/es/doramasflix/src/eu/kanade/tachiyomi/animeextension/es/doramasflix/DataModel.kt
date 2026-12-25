package eu.kanade.tachiyomi.animeextension.es.doramasflix

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// -----------------------Details models------------------------//
@Serializable
data class DataDetails(
    val detailDorama: Details? = null,
    val detailMovie: Details? = null,
)

@Serializable
data class Details(
    @SerialName("_id")
    val id: String,
    val name: String,
    @SerialName("name_es")
    val nameEs: String? = null,
    val overview: String? = null,
    @SerialName("poster_path")
    val posterPath: String? = null,
    val poster: String? = null,
    val isFinish: Boolean? = null,
    val genres: List<NamedItem>? = null,
    val networks: List<NamedItem>? = null,
    val cast: List<NamedItem>? = null,
    val seasons: List<Season>? = null,
)

@Serializable
data class NamedItem(
    val name: String? = null,
)

@Serializable
data class Season(
    @SerialName("season_number")
    val seasonNumber: Long,
    val emision: Boolean? = null,
)

// -----------------------Episode Model------------------------//
@Serializable
data class DataEpisode(
    val paginationEpisode: PaginationEpisode,
)

@Serializable
data class PaginationEpisode(
    val pageInfo: PageInfo,
    val items: List<ListEpisode> = emptyList(),
)

@Serializable
data class ListEpisode(
    @SerialName("_id")
    val id: String,
    val name: String? = null,
    val slug: String,
    @SerialName("air_date")
    val airDate: String? = null,
    @SerialName("season_number")
    val seasonNumber: Long? = null,
    @SerialName("episode_number")
    val episodeNumber: Long? = null,
)

// -----------------------Pagination Model------------------------//

@Serializable
data class DataPagination(
    val paginationDorama: Pagination? = null,
    val paginationMovie: Pagination? = null,
    val searchFullDoramas: Pagination? = null,
    val searchFullMovies: Pagination? = null,
)

@Serializable
data class Pagination(
    val pageInfo: PageInfo,
    val items: List<Item> = emptyList(),
)

@Serializable
data class PageInfo(
    val hasNextPage: Boolean = false,
)

@Serializable
data class Item(
    @SerialName("_id")
    val id: String,
    val name: String,
    @SerialName("name_es")
    val nameEs: String? = null,
    val slug: String,
    @SerialName("poster_path")
    val posterPath: String? = null,
    val poster: String? = null,
    @SerialName("__typename")
    val typename: String,
)

// -------------------------------------------------------

@Serializable
data class VideoToken(
    val link: String?,
    val server: String?,
    val app: String?,
    val iat: Long?,
    val exp: Long?,
)

// ------------------------------------------------

@Serializable
data class TokenModel(
    val props: PropsToken = PropsToken(),
    val page: String? = null,
    val query: QueryToken = QueryToken(),
    val buildId: String? = null,
    val isFallback: Boolean? = false,
    val isExperimentalCompile: Boolean? = false,
    val gssp: Boolean? = false,
)

@Serializable
data class PropsToken(
    val pageProps: PagePropsToken = PagePropsToken(),
    @SerialName("__N_SSP")
    val nSsp: Boolean? = false,
)

@Serializable
data class PagePropsToken(
    val token: String? = null,
    val name: String? = null,
    val app: String? = null,
    val server: String? = null,
    val iosapp: String? = null,
    val externalLink: String? = null,
)

@Serializable
data class QueryToken(
    val token: String? = null,
)

@Serializable
data class RscLink(
    val server: String? = null,
    val lang: String? = null,
    val link: String? = null,
)
