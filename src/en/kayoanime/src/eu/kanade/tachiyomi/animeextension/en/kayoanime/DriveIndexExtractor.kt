package eu.kanade.tachiyomi.animeextension.en.kayoanime

import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.network.awaitSuccess
import keiyoushi.utils.parallelFlatMap
import keiyoushi.utils.toJsonRequestBody
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import uy.kohesive.injekt.injectLazy
import java.util.concurrent.TimeUnit

class DriveIndexExtractor(client: OkHttpClient, private val headers: Headers) {

    // An index that lost its access to Drive only says so after 10 to 20 seconds
    private val client = client.newBuilder().callTimeout(6, TimeUnit.SECONDS).build()

    private val json: Json by injectLazy()

    suspend fun getEpisodesFromIndex(
        indexUrl: String,
        path: String,
        trimName: Boolean,
    ): List<SEpisode> {
        val basePathCounter = indexUrl.toHttpUrl().pathSegments.size

        suspend fun traverseDirectory(url: String, depth: Int): List<SEpisode> {
            val files = mutableListOf<ResponseData.DataObject.FileObject>()
            var newToken: String? = ""
            var newPageIndex = 0

            while (newToken != null) {
                val popHeaders = headers.newBuilder()
                    .add("Accept", "*/*")
                    .add("Origin", "https://${url.toHttpUrl().host}")
                    .add("Referer", url.toHttpUrl().toString())
                    .build()

                val popBody = buildJsonObject {
                    put("id", "")
                    put("type", "folder")
                    put("password", "")
                    put("page_token", newToken)
                    put("page_index", newPageIndex)
                }.toJsonRequestBody()

                val parsedBody = client.newCall(POST(url, body = popBody, headers = popHeaders)).awaitSuccess()
                    .use { it.body.string() }
                val parsed = json.decodeFromString<ResponseData>(parsedBody)

                files.addAll(parsed.data.files)

                newToken = parsed.nextPageToken
                newPageIndex += 1
            }

            return files.parallelFlatMap { item ->
                when {
                    item.mimeType.endsWith("folder") && depth < MAX_DEPTH ->
                        traverseDirectory(joinUrl(url, item.name).addSuffix("/"), depth + 1)

                    item.mimeType.startsWith("video/") -> {
                        val epUrl = joinUrl(url, item.name)
                        val paths = epUrl.toHttpUrl().pathSegments

                        // Get other info
                        val season = if (paths.size == basePathCounter) {
                            ""
                        } else {
                            paths[basePathCounter - 1]
                        }
                        val seasonInfoRegex = """(\([\s\w-]+\))(?: ?\[[\s\w-]+\])?${'$'}""".toRegex()
                        val seasonInfo = if (seasonInfoRegex.containsMatchIn(season)) {
                            "${seasonInfoRegex.find(season)!!.groups[1]!!.value} • "
                        } else {
                            ""
                        }
                        val extraInfo = if (paths.size > basePathCounter) {
                            "/$path/" + paths.subList(basePathCounter - 1, paths.size - 1).joinToString("/") { it.trimInfo() }
                        } else {
                            "/$path"
                        }
                        val size = item.size?.toLongOrNull()?.let { formatFileSize(it) }

                        listOf(
                            SEpisode.create().apply {
                                name = if (trimName) item.name.trimInfo() else item.name
                                this.url = epUrl
                                scanlator = "${if (size == null) "" else "$size"} • $seasonInfo$extraInfo"
                                date_upload = -1L
                            },
                        )
                    }

                    else -> emptyList()
                }
            }
        }

        return traverseDirectory(indexUrl, 0).onEachIndexed { index, episode -> episode.episode_number = index + 1F }
    }

    @Serializable
    data class ResponseData(
        val nextPageToken: String? = null,
        val data: DataObject,
    ) {
        @Serializable
        data class DataObject(
            val files: List<FileObject>,
        ) {
            @Serializable
            data class FileObject(
                val mimeType: String,
                val id: String,
                val name: String,
                val modifiedTime: String? = null,
                val size: String? = null,
            )
        }
    }

    private fun String.trimInfo(): String {
        var newString = this.replaceFirst("""^\[\w+\] ?""".toRegex(), "")
        val regex = """( ?\[[\s\w-]+\]| ?\([\s\w-]+\))(\.mkv|\.mp4|\.avi)?${'$'}""".toRegex()

        while (regex.containsMatchIn(newString)) {
            newString = regex.replace(newString) { matchResult ->
                matchResult.groups[2]?.value ?: ""
            }
        }

        return newString.trim()
    }

    private fun String.addSuffix(suffix: String): String = if (this.endsWith(suffix)) {
        this
    } else {
        this.plus(suffix)
    }

    private fun joinUrl(path1: String, path2: String): String = path1.removeSuffix("/") + "/" + path2.removePrefix("/")

    private fun formatFileSize(bytes: Long): String = when {
        bytes >= 1073741824 -> "%.2f GB".format(bytes / 1073741824.0)
        bytes >= 1048576 -> "%.2f MB".format(bytes / 1048576.0)
        bytes >= 1024 -> "%.2f KB".format(bytes / 1024.0)
        bytes > 1 -> "$bytes bytes"
        bytes == 1L -> "$bytes byte"
        else -> ""
    }

    companion object {
        private const val MAX_DEPTH = 3
    }
}
