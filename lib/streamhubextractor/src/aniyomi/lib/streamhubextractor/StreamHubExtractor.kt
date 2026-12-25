package aniyomi.lib.streamhubextractor

import eu.kanade.tachiyomi.animesource.model.Video
import okhttp3.OkHttpClient

// StreamHub and the domain of its playlists have been gone since October 2025, so there is nothing to ask.
@Suppress("UNUSED_PARAMETER")
class StreamHubExtractor(client: OkHttpClient) {
    fun videosFromUrl(url: String, prefix: String = ""): List<Video> = emptyList()
}
