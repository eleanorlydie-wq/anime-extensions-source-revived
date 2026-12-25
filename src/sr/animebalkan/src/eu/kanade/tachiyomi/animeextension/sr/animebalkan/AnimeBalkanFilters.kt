package eu.kanade.tachiyomi.animeextension.sr.animebalkan

import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.multisrc.animestream.AnimeStreamFilters

object AnimeBalkanFilters {
    private class UrlFilter(val param: String, name: String, vals: Array<Pair<String, String>>) : AnimeStreamFilters.QueryPartFilter(name, vals)

    private class Genre(name: String) : AnimeFilter.TriState(name)

    private class GenreFilter : AnimeFilter.Group<Genre>("Žanrovi", GENRE_LIST.map(::Genre))

    val FILTER_LIST
        get() = AnimeFilterList(
            UrlFilter("sort", "Sortiraj po", SORT_LIST),
            UrlFilter("status", "Status", STATUS_LIST),
            UrlFilter("type", "Tip", TYPE_LIST),
            GenreFilter(),
        )

    internal fun getSearchParameters(filters: AnimeFilterList): List<Pair<String, String>> {
        val genres = filters.filterIsInstance<GenreFilter>().flatMap { it.state }

        return buildList {
            filters.filterIsInstance<UrlFilter>().mapTo(this) { it.param to it.toQueryPart() }
            add("genres" to genres.filter { it.isIncluded() }.joinToString(",") { it.name })
            add("exclude" to genres.filter { it.isExcluded() }.joinToString(",") { it.name })
        }.filter { it.second.isNotEmpty() }
    }

    private val SORT_LIST = arrayOf(
        "Najpopularniji" to "popular",
        "Najnovije dodato" to "latest",
        "Najbolje ocenjeno" to "rating",
        "Najviše epizoda" to "episodes",
        "Naziv (A-Z)" to "az",
    )

    private val STATUS_LIST = arrayOf(
        "Svi statusi" to "",
        "Završeno" to "Completed",
        "U toku" to "Ongoing",
        "Pauzirano" to "Hiatus",
    )

    private val TYPE_LIST = arrayOf(
        "Svi tipovi" to "",
        "Serija" to "TV",
        "Film" to "Movie",
        "OVA" to "OVA",
        "Live Action" to "Live Action",
    )

    private val GENRE_LIST = listOf(
        "Akcija",
        "Automobili",
        "Avantura",
        "Borilačke Veštine",
        "Boys Love",
        "Deca",
        "Dementija",
        "Demoni",
        "Drama",
        "Ecchi",
        "Fantazija",
        "Harem",
        "Horor",
        "Igra",
        "Istorijski",
        "Josei",
        "Komedija",
        "Magija",
        "Mecha",
        "Misterija",
        "Mitologija",
        "Muzika",
        "Natprirodno",
        "Naučna Fantastika",
        "Parodija",
        "Policija",
        "Psihološki",
        "Romansa",
        "Samuraji",
        "Seinen",
        "Shoujo",
        "Shoujo Ai",
        "Shounen",
        "Shounen Ai",
        "Sinhronizovano",
        "Sportski",
        "Supermoći",
        "Suspense",
        "Svemir",
        "Triler",
        "Vampiri",
        "Vojni",
        "Škola",
        "Životni",
    )
}
