package aniyomi.lib.chillxextractor

import eu.kanade.tachiyomi.animesource.model.Video
import okhttp3.Headers
import okhttp3.OkHttpClient

// Chillx and all its mirror domains have been gone since 2025, so there is nothing to ask.
@Suppress("UNUSED_PARAMETER")
class ChillxExtractor(client: OkHttpClient, headers: Headers) {
    fun videoFromUrl(url: String, prefix: String = "Chillx - "): List<Video> = emptyList()
}
