package aniyomi.lib.fusevideoextractor

import eu.kanade.tachiyomi.animesource.model.Video
import okhttp3.Headers
import okhttp3.OkHttpClient

// Fusevideo is gone: its domains lead nowhere (seen in December 2026), so there is nothing to ask.
@Suppress("UNUSED_PARAMETER")
class FusevideoExtractor(client: OkHttpClient, headers: Headers) {
    fun videosFromUrl(url: String, prefix: String = ""): List<Video> = emptyList()
}
