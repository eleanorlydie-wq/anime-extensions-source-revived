package aniyomi.lib.rapidcloudextractor

import android.content.SharedPreferences
import eu.kanade.tachiyomi.animesource.model.Video
import okhttp3.Headers
import okhttp3.OkHttpClient

// RapidCloud went away with the sites it served in 2026, so there is nothing to ask.
@Suppress("UNUSED_PARAMETER")
class RapidCloudExtractor(
    client: OkHttpClient,
    headers: Headers,
    preferences: SharedPreferences,
) {
    fun getVideosFromUrl(url: String, type: String, name: String): List<Video> = emptyList()
}
