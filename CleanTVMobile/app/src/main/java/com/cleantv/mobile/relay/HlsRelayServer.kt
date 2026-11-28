package com.cleantv.mobile.relay

import android.content.Context
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegKitConfig
import java.io.BufferedReader
import java.io.FileInputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

data class StreamSource(
    val url: String,
    val audioUrl: String = "",
    val referer: String = "https://vtvgo.vn/",
    val userAgent: String = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36",
    val cookie: String = "",
)

/**
 * Local HTTP server that relays VTVgo HLS (.m3u8) directly or muxes separate
 * YouTube Video+Audio streams into MPEG-TS via FFmpegKit for Panasonic DLNA.
 */
class HlsRelayServer(
    private val context: Context,
    private val port: Int = 8088,
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()

    @Volatile
    var currentSource: StreamSource? = null

    fun start() {
        if (running.getAndSet(true)) return
        serverSocket = ServerSocket(port)
        pool.execute {
            while (running.get()) {
                try {
                    val client = serverSocket?.accept() ?: break
                    pool.execute { handleClient(client) }
                } catch (_: Exception) {
                    if (!running.get()) break
                }
            }
        }
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    private fun handleClient(socket: Socket) {
        socket.use { client ->
            val reader = BufferedReader(InputStreamReader(client.getInputStream()))
            val requestLine = reader.readLine() ?: return
            var rangeHeader: String? = null
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Range:", ignoreCase = true)) {
                    rangeHeader = line.substringAfter(":").trim()
                }
            }

            val parts = requestLine.split(" ")
            val method = parts.getOrNull(0)?.uppercase().orEmpty()
            val path = parts.getOrNull(1).orEmpty()
            val headOnly = method == "HEAD"
            val src = currentSource
            val out = client.getOutputStream()

            if (src == null) {
                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                return
            }

            if (path.startsWith("/live.ts")) {
                val needsFfmpegMux = src.audioUrl.isNotBlank() || !src.url.contains(".m3u8", ignoreCase = true)
                if (needsFfmpegMux) {
                    streamViaFfmpegPipe(src, out, headOnly)
                } else {
                    streamHlsAsMpegTs(src, out, headOnly)
                }
            } else {
                proxyDirect(src, rangeHeader, out, headOnly)
            }
        }
    }

    private fun streamViaFfmpegPipe(src: StreamSource, out: OutputStream, headOnly: Boolean) {
        val headers = (
            "HTTP/1.1 200 OK\r\n" +
                "Content-Type: video/vnd.dlna.mpeg-tts\r\n" +
                "transferMode.dlna.org: Streaming\r\n" +
                "Connection: close\r\n\r\n"
            ).toByteArray()
        out.write(headers)
        out.flush()
        if (headOnly) return

        val pipePath = FFmpegKitConfig.registerNewFFmpegPipe(context)
        val args = mutableListOf("-y", "-loglevel", "error")
        val headerStr = buildString {
            if (src.referer.isNotBlank()) append("Referer: ${src.referer}\r\n")
            if (src.userAgent.isNotBlank()) append("User-Agent: ${src.userAgent}\r\n")
            if (src.cookie.isNotBlank()) append("Cookie: ${src.cookie}\r\n")
        }
        if (headerStr.isNotBlank()) {
            args.addAll(listOf("-headers", headerStr))
        }
        args.addAll(listOf("-i", src.url))

        if (src.audioUrl.isNotBlank()) {
            if (headerStr.isNotBlank()) {
                args.addAll(listOf("-headers", headerStr))
            }
            args.addAll(listOf("-i", src.audioUrl, "-map", "0:v:0", "-map", "1:a:0"))
        }

        args.addAll(
            listOf(
                "-c:v", "copy",
                "-c:a", "aac",
                "-b:a", "128k",
                "-f", "mpegts",
                pipePath,
            ),
        )

        val session = FFmpegKit.executeWithArgumentsAsync(args.toTypedArray()) { }
        try {
            FileInputStream(pipePath).use { input ->
                val buf = ByteArray(32768)
                while (running.get() && currentSource?.url == src.url) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                }
            }
            out.flush()
        } catch (_: Exception) {
            // TV disconnected or source switched
        } finally {
            runCatching { session.cancel() }
            runCatching { FFmpegKitConfig.closeFFmpegPipe(pipePath) }
        }
    }

    private fun streamHlsAsMpegTs(src: StreamSource, out: OutputStream, headOnly: Boolean = false) {
        val headers = (
            "HTTP/1.1 200 OK\r\n" +
                "Content-Type: video/vnd.dlna.mpeg-tts\r\n" +
                "transferMode.dlna.org: Streaming\r\n" +
                "Connection: close\r\n\r\n"
            ).toByteArray()
        out.write(headers)
        out.flush()
        if (headOnly) return

        val seenSegments = LinkedHashSet<String>()
        var playlistUrl = resolveVariantPlaylist(src.url, src)

        while (running.get() && currentSource?.url == src.url) {
            val playlistText = runCatching { fetchText(playlistUrl, src) }.getOrNull()
            if (playlistText == null) {
                Thread.sleep(1500)
                continue
            }

            val segments = parseSegments(playlistText, playlistUrl)
            if (segments.isEmpty()) {
                playlistUrl = resolveVariantPlaylist(src.url, src)
                Thread.sleep(1500)
                continue
            }

            var streamedAny = false
            for (segUrl in segments) {
                if (!running.get() || currentSource?.url != src.url) return
                if (!seenSegments.add(segUrl)) continue
                if (seenSegments.size > 120) {
                    val it = seenSegments.iterator()
                    if (it.hasNext()) {
                        it.next()
                        it.remove()
                    }
                }
                var ok = pipeUrlToOutput(segUrl, src, out)
                if (!ok && running.get() && currentSource?.url == src.url) {
                    Thread.sleep(300)
                    ok = pipeUrlToOutput(segUrl, src, out)
                }
                if (!ok) return
                streamedAny = true
            }

            if (!playlistText.contains("#EXT-X-ENDLIST")) {
                Thread.sleep(if (streamedAny) 700 else 1200)
            } else {
                break
            }
        }
    }

    private fun resolveVariantPlaylist(masterUrl: String, src: StreamSource): String {
        val text = runCatching { fetchText(masterUrl, src) }.getOrNull() ?: return masterUrl
        if (!text.contains("#EXT-X-STREAM-INF")) return masterUrl

        var chosenUrl = masterUrl
        var chosenBandwidth = -1
        var fallbackUrl = masterUrl
        var pendingBandwidth = 0
        for (rawLine in text.lines()) {
            val line = rawLine.trim()
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                pendingBandwidth = Regex("BANDWIDTH=(\\d+)").find(line)
                    ?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            } else if (line.isNotEmpty() && !line.startsWith("#")) {
                val resolved = resolveRelativeUrl(masterUrl, line)
                if (fallbackUrl == masterUrl) fallbackUrl = resolved
                if (pendingBandwidth in 500_000..3_500_000 && pendingBandwidth >= chosenBandwidth) {
                    chosenBandwidth = pendingBandwidth
                    chosenUrl = resolved
                }
            }
        }
        return if (chosenBandwidth > 0) chosenUrl else fallbackUrl
    }

    private fun parseSegments(playlist: String, baseUrl: String): List<String> =
        playlist.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { resolveRelativeUrl(baseUrl, it) }

    private fun resolveRelativeUrl(baseUrl: String, relative: String): String =
        runCatching { URL(URL(baseUrl), relative).toString() }.getOrDefault(relative)

    private fun fetchText(targetUrl: String, src: StreamSource): String {
        val conn = openConn(targetUrl, src)
        return conn.inputStream.bufferedReader().use { it.readText() }
    }

    private fun pipeUrlToOutput(targetUrl: String, src: StreamSource, out: OutputStream): Boolean {
        return try {
            val conn = openConn(targetUrl, src)
            val buf = ByteArray(32768)
            conn.inputStream.use { input ->
                while (running.get()) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                }
            }
            out.flush()
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun proxyDirect(src: StreamSource, rangeHeader: String?, out: OutputStream, headOnly: Boolean = false) {
        try {
            val conn = openConn(src.url, src).apply {
                if (headOnly) requestMethod = "HEAD"
                if (rangeHeader != null) setRequestProperty("Range", rangeHeader)
            }
            val code = conn.responseCode
            val contentType = conn.contentType ?: "video/mp4"
            val contentLen = conn.getHeaderField("Content-Length")
            val contentRange = conn.getHeaderField("Content-Range")
            val statusText = if (code == 206) "Partial Content" else "OK"
            val sb = StringBuilder("HTTP/1.1 $code $statusText\r\n")
            sb.append("Content-Type: $contentType\r\n")
            if (contentLen != null) sb.append("Content-Length: $contentLen\r\n")
            if (contentRange != null) sb.append("Content-Range: $contentRange\r\n")
            sb.append("Accept-Ranges: bytes\r\n")
            sb.append("transferMode.dlna.org: Streaming\r\n")
            sb.append("Connection: close\r\n\r\n")
            out.write(sb.toString().toByteArray())
            out.flush()
            if (headOnly) return

            val buf = ByteArray(32768)
            conn.inputStream.use { input ->
                while (running.get()) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                }
            }
            out.flush()
        } catch (_: Exception) {
            // Client disconnected or upstream failed
        }
    }

    private fun openConn(targetUrl: String, src: StreamSource): HttpURLConnection =
        (URL(targetUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 10000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", src.userAgent)
            if (src.referer.isNotBlank()) setRequestProperty("Referer", src.referer)
            if (src.cookie.isNotBlank()) setRequestProperty("Cookie", src.cookie)
        }
}
