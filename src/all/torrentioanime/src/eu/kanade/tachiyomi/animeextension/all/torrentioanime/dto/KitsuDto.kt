package eu.kanade.tachiyomi.animeextension.all.torrentioanime.dto

import kotlinx.serialization.Serializable

@Serializable
data class KitsuMappings(
    val data: List<KitsuMapping> = emptyList(),
)

@Serializable
data class KitsuMapping(
    val relationships: KitsuRelationships? = null,
)

@Serializable
data class KitsuRelationships(
    val item: KitsuItem? = null,
)

@Serializable
data class KitsuItem(
    val data: KitsuItemData? = null,
)

@Serializable
data class KitsuItemData(
    val id: String,
)
