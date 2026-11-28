package com.cleantv.mobile.youtube

import com.cleantv.mobile.relay.StreamSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.net.HttpURLConnection
import java.net.URL

data class ExtractedYouTube(
    val title: String,
    val source: StreamSource,
)

private const val YT_USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/120.0.0.0 Safari/537.36"

private class SimpleHttpDownloader : Downloader() {
    override fun execute(request: Request): Response {
        val conn = (URL(request.url()).openConnection() as HttpURLConnection).apply {
            requestMethod = request.httpMethod()
            connectTimeout = 10000
            readTimeout = 15000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", YT_USER_AGENT)
            request.headers().forEach { (key, values) ->
                values.forEach { value -> addRequestProperty(key, value) }
            }
        }
        val body = request.dataToSend()
        if (body != null && body.isNotEmpty()) {
            conn.doOutput = true
            conn.outputStream.use { it.write(body) }
        }
        val code = conn.responseCode
        val msg = conn.responseMessage.orEmpty()
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        val headers = conn.headerFields.filterKeys { it != null }
        return Response(code, msg, headers, text, conn.url.toString())
    }
}

object YouTubeStreamExtractor {
    @Volatile
    private var initialized = false

    fun ensureInitialized() {
        if (!initialized) {
            synchronized(this) {
                if (!initialized) {
                    NewPipe.init(SimpleHttpDownloader())
                    initialized = true
                }
            }
        }
    }

    fun extractVideoId(pageUrl: String): String? {
        val watchMatch = Regex("[?&]v=([A-Za-z0-9_-]{11})").find(pageUrl)
        if (watchMatch != null) return watchMatch.groupValues[1]
        val shortsMatch = Regex("/shorts/([A-Za-z0-9_-]{11})").find(pageUrl)
        return shortsMatch?.groupValues?.get(1)
    }

    suspend fun extractPlayableStream(videoId: String): ExtractedYouTube = withContext(Dispatchers.IO) {
        ensureInitialized()
        val info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$videoId")
        val title = info.name.ifBlank { "YouTube" }

        val hls = info.hlsUrl
        if (!hls.isNullOrBlank()) {
            return@withContext ExtractedYouTube(
                title = title,
                source = StreamSource(
                    url = hls,
                    referer = "https://www.youtube.com/",
                    userAgent = YT_USER_AGENT,
                ),
            )
        }

        val mp4Muxed = info.videoStreams
            .filter { it.format == MediaFormat.MPEG_4 && !it.content.isNullOrBlank() }
            .maxByOrNull { it.height }
            ?: info.videoStreams.firstOrNull { !it.content.isNullOrBlank() }
            ?: throw IllegalStateException("Không tìm thấy luồng H.264/MP4 tương thích TV cho video này")

        ExtractedYouTube(
            title = title,
            source = StreamSource(
                url = mp4Muxed.content,
                referer = "https://www.youtube.com/",
                userAgent = YT_USER_AGENT,
            ),
        )
    }
}
