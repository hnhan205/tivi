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
            val (videoHls, audioHls) = parseDemuxedHls(hls)
            return@withContext ExtractedYouTube(
                title = title,
                source = StreamSource(
                    url = videoHls,
                    audioUrl = audioHls,
                    referer = "https://www.youtube.com/",
                    userAgent = YT_USER_AGENT,
                ),
            )
        }

        val h264Video = info.videoOnlyStreams
            .filter {
                it.format == MediaFormat.MPEG_4 &&
                    !it.content.isNullOrBlank() &&
                    it.height in 240..720 &&
                    (it.codec.orEmpty().contains("avc", ignoreCase = true) || it.codec.isNullOrBlank())
            }
            .maxByOrNull { it.height }
            ?: info.videoOnlyStreams
                .filter { it.format == MediaFormat.MPEG_4 && !it.content.isNullOrBlank() }
                .minByOrNull { it.height }

        val aacAudio = info.audioStreams
            .filter { it.format == MediaFormat.M4A && !it.content.isNullOrBlank() }
            .maxByOrNull { it.averageBitrate }
            ?: info.audioStreams.firstOrNull { !it.content.isNullOrBlank() }

        if (h264Video != null && aacAudio != null) {
            return@withContext ExtractedYouTube(
                title = title,
                source = StreamSource(
                    url = h264Video.content,
                    audioUrl = aacAudio.content,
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

    private fun parseDemuxedHls(masterUrl: String): Pair<String, String> {
        val text = runCatching {
            val conn = (URL(masterUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 8000
                setRequestProperty("User-Agent", YT_USER_AGENT)
            }
            conn.inputStream.bufferedReader().use { it.readText() }
        }.getOrNull() ?: return masterUrl to ""

        val audioUri = Regex("""#EXT-X-MEDIA:TYPE=AUDIO[^\r\n]*URI="([^"]+)"""")
            .find(text)?.groupValues?.getOrNull(1)
            ?.let { resolveUrl(masterUrl, it) }
            .orEmpty()

        var chosenVideo = masterUrl
        var chosenBw = -1
        var fallbackVideo = masterUrl
        var pendingBw = 0
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                pendingBw = Regex("BANDWIDTH=(\\d+)").find(line)
                    ?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            } else if (line.isNotEmpty() && !line.startsWith("#")) {
                val resolved = resolveUrl(masterUrl, line)
                if (fallbackVideo == masterUrl) fallbackVideo = resolved
                if (pendingBw in 400_000..3_500_000 && pendingBw >= chosenBw) {
                    chosenBw = pendingBw
                    chosenVideo = resolved
                }
            }
        }
        val finalVideo = if (chosenBw > 0) chosenVideo else fallbackVideo
        return finalVideo to audioUri
    }

    private fun resolveUrl(baseUrl: String, relative: String): String =
        runCatching { URL(URL(baseUrl), relative).toString() }.getOrDefault(relative)
}
