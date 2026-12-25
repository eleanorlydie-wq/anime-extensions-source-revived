package aniyomi.lib.gogostreamextractor

import eu.kanade.tachiyomi.animesource.model.Video
import okhttp3.OkHttpClient

// The Gogostream and Vidstreaming player domains have been gone since 2025, so there is nothing to ask.
@Suppress("UNUSED_PARAMETER")
class GogoStreamExtractor(client: OkHttpClient) {
    fun videosFromUrl(serverUrl: String): List<Video> = emptyList()
}
