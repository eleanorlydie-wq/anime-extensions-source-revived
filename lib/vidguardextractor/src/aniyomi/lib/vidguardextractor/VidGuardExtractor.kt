package aniyomi.lib.vidguardextractor

import eu.kanade.tachiyomi.animesource.model.Video
import okhttp3.OkHttpClient

// VidGuard and all its mirror domains have been gone since December 2025, so there is nothing to ask.
@Suppress("UNUSED_PARAMETER")
class VidGuardExtractor(client: OkHttpClient) {
    fun videosFromUrl(url: String, prefix: String): List<Video> = emptyList()

    fun videosFromUrl(url: String, videoNameGen: (String) -> String = { quality -> "VidGuard:$quality" }): List<Video> = emptyList()
}
