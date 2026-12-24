package eu.kanade.tachiyomi.animeextension.es.beatzanime

import eu.kanade.tachiyomi.animesource.model.AnimeFilter

open class UriPartFilter(
    name: String,
    val param: String,
    private val vals: Array<Pair<String, String>>,
    defaultValue: String? = null,
) : AnimeFilter.Select<String>(
    name,
    vals.map { it.first }.toTypedArray(),
    vals.indexOfFirst { it.second == defaultValue }.takeIf { it != -1 } ?: 0,
) {
    fun getValue(): String = vals[state].second
}

class SourceFilter :
    UriPartFilter(
        "Fuente",
        "fuente",
        arrayOf(
            Pair("Todos", ""),
            Pair("BDRip", "BDRip"),
            Pair("WebRip", "WebRip"),
        ),
    )

class StatusFilter :
    UriPartFilter(
        "Estado",
        "estado",
        arrayOf(
            Pair("Todos", ""),
            Pair("En Emision", "En Emision"),
            Pair("Finalizado", "Finalizado"),
        ),
    )

class TypeFilter :
    UriPartFilter(
        "Tipo",
        "tipo-anime",
        arrayOf(
            Pair("Todos", ""),
            Pair("Serie", "Serie"),
            Pair("Pelicula", "Pelicula"),
        ),
    )
