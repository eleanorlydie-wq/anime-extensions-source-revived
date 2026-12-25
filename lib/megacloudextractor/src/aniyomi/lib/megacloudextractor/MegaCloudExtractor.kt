package aniyomi.lib.megacloudextractor

import eu.kanade.tachiyomi.animesource.model.Video
import okhttp3.Headers
import okhttp3.OkHttpClient

// MegaCloud went away with the sites it served in 2026, so there is nothing to ask.
@Suppress("UNUSED_PARAMETER")
class MegaCloudExtractor(
    client: OkHttpClient,
    headers: Headers,
    megaCloudAPI: String,
) {
    fun getVideosFromUrl(
        url: String,
        type: String,
        name: String,
        withM3u8Server: Boolean = false,
    ): List<Video> = emptyList()
}
