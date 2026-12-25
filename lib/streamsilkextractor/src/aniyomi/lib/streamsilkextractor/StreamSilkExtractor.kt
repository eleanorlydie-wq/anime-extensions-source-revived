package aniyomi.lib.streamsilkextractor

import eu.kanade.tachiyomi.animesource.model.Video
import keiyoushi.utils.commonEmptyHeaders
import okhttp3.Headers
import okhttp3.OkHttpClient

// StreamSilk has been gone since 2026, so there is nothing to ask.
@Suppress("UNUSED_PARAMETER")
class StreamSilkExtractor(client: OkHttpClient, headers: Headers = commonEmptyHeaders) {
    fun videosFromUrl(url: String, prefix: String): List<Video> = emptyList()

    fun videosFromUrl(url: String, videoNameGen: (String) -> String = { quality -> "StreamSilk:$quality" }): List<Video> = emptyList()
}
