import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

private const val VERSION = "1.1"
private const val UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"

private fun log(msg: String) {
    println("[" + SimpleDateFormat("HH:mm:ss").format(Date()) + "] " + msg)
}

// ---------------------------------------------------------------- JSON a mano
private fun q(s: String?): String {
    val t = s ?: ""
    val sb = StringBuilder("\"")
    for (c in t) {
        when (c) {
            '\\' -> sb.append("\\\\")
            '"' -> sb.append("\\\"")
            '\n' -> sb.append("\\n")
            '\r' -> sb.append("\\r")
            '\t' -> sb.append("\\t")
            else -> if (c < ' ') sb.append(String.format("\\u%04x", c.code)) else sb.append(c)
        }
    }
    return sb.append('"').toString()
}

private fun itemJson(i: StreamInfoItem): String {
    val thumb = i.thumbnails.maxByOrNull { it.height }?.url ?: ""
    return "{" +
        "\"url\":" + q(i.url) + "," +
        "\"title\":" + q(i.name) + "," +
        "\"uploader\":" + q(i.uploaderName) + "," +
        "\"views\":" + i.viewCount + "," +
        "\"duration\":" + i.duration + "," +
        "\"thumb\":" + q(thumb) +
        "}"
}

private fun itemsJson(list: List<StreamInfoItem>): String =
    list.joinToString(",", "[", "]") { itemJson(it) }

// ---------------------------------------------------------------- YouTube (NewPipeExtractor)
private class Topic(val title: String, val keys: List<String>, val queries: List<String>)

// Varias búsquedas por tema: cada vez se eligen otras, así el contenido cambia
private fun topics(year: Int): List<Topic> = listOf(
    Topic(
        "Música", listOf("music"),
        listOf(
            "música más escuchada $year", "salsa $year", "reguetón $year", "cumbia $year",
            "baladas románticas $year", "pop hits $year", "bachata $year", "rock en español",
            "música para bailar $year", "mix música latina $year"
        )
    ),
    Topic(
        "Juegos", listOf("gaming", "game"),
        listOf(
            "videojuegos gameplay $year", "minecraft $year", "fortnite $year", "gta gameplay",
            "roblox $year", "free fire $year", "ea fc $year", "call of duty gameplay",
            "mejores juegos $year", "gameplay en español"
        )
    ),
    Topic(
        "Humor", listOf("comed", "funny", "humor"),
        listOf(
            "videos graciosos $year", "comedia stand up español", "bromas graciosas",
            "memes videos $year", "mejores momentos graciosos", "chistes y humor",
            "videos de risa", "caídas graciosas", "parodias $year", "humor en español"
        )
    )
)

private fun loadSectionItems(keys: List<String>, queries: List<String>): List<StreamInfoItem> {
    val pool = ArrayList<StreamInfoItem>()
    // 1) Si YouTube ofrece una lista oficial con ese tema, se suma
    try {
        val kl = ServiceList.YouTube.kioskList
        val id = kl.availableKiosks.firstOrNull { k -> keys.any { k.contains(it, ignoreCase = true) } }
        if (id != null) {
            val ex = kl.getExtractorById(id, null)
            ex.fetchPage()
            pool.addAll(ex.initialPage.items.filterIsInstance<StreamInfoItem>())
        }
    } catch (e: Throwable) {
        // sigue con las búsquedas
    }
    // 2) Dos búsquedas elegidas al azar entre muchas
    for (query in queries.shuffled().take(2)) {
        try {
            val se = ServiceList.YouTube.getSearchExtractor(query)
            se.fetchPage()
            pool.addAll(se.initialPage.items.filterIsInstance<StreamInfoItem>())
        } catch (e: Throwable) {
            // si una búsqueda falla, se usan las demás
        }
    }
    // De lo más visto, se muestran 12 al azar
    return pool.distinctBy { it.url }
        .sortedByDescending { it.viewCount }
        .take(24)
        .shuffled()
        .take(12)
}

@Volatile
private var homeCache: Pair<Long, String>? = null

private fun homeJson(force: Boolean): String {
    val now = System.currentTimeMillis()
    val cached = homeCache
    if (!force && cached != null && now - cached.first < 3 * 60 * 1000L) return cached.second

    val year = Calendar.getInstance().get(Calendar.YEAR)
    val pool = Executors.newFixedThreadPool(3)
    try {
        val futures = topics(year).map { t ->
            t.title to pool.submit(Callable<List<StreamInfoItem>> { loadSectionItems(t.keys, t.queries) })
        }
        val sections = futures
            .map { f ->
                f.first to (try {
                    f.second.get()
                } catch (e: Throwable) {
                    emptyList<StreamInfoItem>()
                })
            }
            .filter { it.second.isNotEmpty() }
        val json = sections.joinToString(",", "{\"sections\":[", "]}") { s ->
            "{\"title\":" + q(s.first) + ",\"items\":" + itemsJson(s.second) + "}"
        }
        if (sections.isNotEmpty()) homeCache = now to json
        return json
    } finally {
        pool.shutdown()
    }
}

private fun searchJson(query: String): String {
    val ex = ServiceList.YouTube.getSearchExtractor(query)
    ex.fetchPage()
    val items = ex.initialPage.items.filterIsInstance<StreamInfoItem>()
    return "{\"items\":" + itemsJson(items) + "}"
}

private class Resolved(
    val url: String,
    val mime: String,
    val mode: String,
    val label: String,
    val title: String,
    val related: List<StreamInfoItem>,
    val expires: Long
)

private val resolvedCache = ConcurrentHashMap<String, Resolved>()

private fun resolve(videoUrl: String, preferMp4: Boolean): Resolved {
    val key = videoUrl + (if (preferMp4) "|mp4" else "|auto")
    val now = System.currentTimeMillis()
    val c = resolvedCache[key]
    if (c != null && c.expires > now) return c

    val info = StreamInfo.getInfo(ServiceList.YouTube, videoUrl)
    val related = info.relatedItems.filterIsInstance<StreamInfoItem>()
    val hls = info.hlsUrl
    log(
        "vídeo \"" + info.name + "\": audio+vídeo=" + info.videoStreams.size +
            ", solo vídeo=" + info.videoOnlyStreams.size +
            ", solo audio=" + info.audioStreams.size +
            ", hls=" + (if (hls.isNullOrEmpty()) "no" else "sí")
    )
    // Lo mejor para la TV: MP4 (H.264 + AAC) con audio y vídeo juntos
    val mp4 = info.videoStreams.filter { it.format == MediaFormat.MPEG_4 }.maxByOrNull { it.height }
    val best = mp4 ?: info.videoStreams.maxByOrNull { it.height }
    val expires = now + 30 * 60 * 1000L
    // "Auto": HLS adapta la calidad sola (hasta 1080p si YouTube lo ofrece).
    // "MP4": un solo archivo con audio y vídeo, de calidad más baja pero muy compatible.
    val useHls = !preferMp4 && !hls.isNullOrEmpty()
    val r = if (useHls) {
        Resolved(hls, "application/vnd.apple.mpegurl", "hls", "auto", info.name, related, expires)
    } else if (best != null) {
        Resolved(
            best.content, best.format?.mimeType ?: "video/mp4", "mp4",
            best.height.toString() + "p", info.name, related, expires
        )
    } else if (!hls.isNullOrEmpty()) {
        Resolved(hls, "application/vnd.apple.mpegurl", "hls", "auto", info.name, related, expires)
    } else {
        error(
            "YouTube no entregó un formato reproducible (audio+vídeo=" + info.videoStreams.size +
                ", hls=no)"
        )
    }
    log("  -> modo " + r.mode + " " + r.label)
    resolvedCache[key] = r
    return r
}

private fun videoJson(videoUrl: String, preferMp4: Boolean): String {
    val r = resolve(videoUrl, preferMp4)
    val streamPath =
        if (r.mode == "mp4") "/stream?url=" + URLEncoder.encode(videoUrl, "UTF-8")
        else "/hls?u=" + URLEncoder.encode(r.url, "UTF-8")
    return "{\"title\":" + q(r.title) + ",\"mode\":" + q(r.mode) + ",\"label\":" + q(r.label) +
        ",\"stream\":" + q(streamPath) + ",\"related\":" + itemsJson(r.related) + "}"
}

// ---------------------------------------------------------------- HTTP
private fun send(ex: HttpExchange, code: Int, type: String, body: ByteArray) {
    ex.responseHeaders.add("Content-Type", type)
    ex.responseHeaders.add("Access-Control-Allow-Origin", "*")
    ex.responseHeaders.add("Cache-Control", "no-store")
    ex.sendResponseHeaders(code, body.size.toLong())
    ex.responseBody.use { it.write(body) }
}

private fun sendJson(ex: HttpExchange, json: String, code: Int = 200) =
    send(ex, code, "application/json; charset=utf-8", json.toByteArray(Charsets.UTF_8))

private fun parseQuery(raw: String?): Map<String, String> {
    val out = HashMap<String, String>()
    if (raw.isNullOrEmpty()) return out
    for (part in raw.split("&")) {
        val i = part.indexOf('=')
        if (i <= 0) continue
        out[URLDecoder.decode(part.substring(0, i), "UTF-8")] =
            URLDecoder.decode(part.substring(i + 1), "UTF-8")
    }
    return out
}

private fun contentType(name: String): String = when {
    name.endsWith(".html") -> "text/html; charset=utf-8"
    name.endsWith(".css") -> "text/css; charset=utf-8"
    name.endsWith(".js") -> "application/javascript; charset=utf-8"
    name.endsWith(".png") -> "image/png"
    name.endsWith(".ico") -> "image/x-icon"
    else -> "application/octet-stream"
}

private fun serveStatic(ex: HttpExchange, path: String) {
    val name = if (path == "/" || path.isEmpty()) "index.html" else path.removePrefix("/")
    if (name.contains("..")) {
        send(ex, 404, "text/plain", "no".toByteArray())
        return
    }
    val stream = Resolved::class.java.getResourceAsStream("/web/$name")
    if (stream == null) {
        send(ex, 404, "text/plain", "no encontrado".toByteArray())
        return
    }
    val bytes = stream.use { it.readBytes() }
    send(ex, 200, contentType(name), bytes)
}

private fun openUpstream(ex: HttpExchange, target: String): HttpURLConnection {
    val conn = URL(target).openConnection() as HttpURLConnection
    conn.connectTimeout = 15000
    conn.readTimeout = 30000
    conn.setRequestProperty("User-Agent", UA)
    val range = ex.requestHeaders.getFirst("Range")
    if (range != null) conn.setRequestProperty("Range", range)
    return conn
}

private fun pipeUpstream(ex: HttpExchange, conn: HttpURLConnection, code: Int, mimeFallback: String) {
    val h = ex.responseHeaders
    val ctype = conn.contentType
    h.add("Content-Type", if (ctype.isNullOrEmpty()) mimeFallback else ctype)
    h.add("Accept-Ranges", "bytes")
    h.add("Access-Control-Allow-Origin", "*")
    val contentRange = conn.getHeaderField("Content-Range")
    if (contentRange != null) h.add("Content-Range", contentRange)
    val len = conn.contentLengthLong
    ex.sendResponseHeaders(code, if (len > 0) len else 0L)
    try {
        conn.inputStream.use { input -> input.copyTo(ex.responseBody, 64 * 1024) }
    } catch (e: IOException) {
        // la TV o el navegador cerró la conexión (por ejemplo al saltar en el vídeo): es normal
    }
}

private fun handleStream(ex: HttpExchange, videoUrl: String) {
    val r = resolve(videoUrl, true)
    val conn = openUpstream(ex, r.url)
    val code = conn.responseCode
    if (code >= 400) {
        resolvedCache.remove(videoUrl + "|mp4")
        log("stream: YouTube respondió " + code)
        sendJson(ex, "{\"error\":\"YouTube respondió " + code + " al pedir el vídeo\"}", 502)
        return
    }
    pipeUpstream(ex, conn, code, r.mime)
}

// ---- HLS: las listas se reescriben para que todo pase por este servidor
private fun proxyUrl(u: String): String = "/hls?u=" + URLEncoder.encode(u, "UTF-8")

private fun absolutize(base: String, ref: String): String =
    try {
        URI(base).resolve(ref).toString()
    } catch (e: Exception) {
        ref
    }

private val uriAttr = Regex("URI=\"([^\"]+)\"")

private fun rewriteLines(base: String, lines: List<String>): String {
    val sb = StringBuilder()
    for (l in lines) {
        if (l.isBlank()) {
            sb.append('\n')
            continue
        }
        if (l.startsWith("#")) {
            sb.append(uriAttr.replace(l) { m -> "URI=\"" + proxyUrl(absolutize(base, m.groupValues[1])) + "\"" })
        } else {
            sb.append(proxyUrl(absolutize(base, l)))
        }
        sb.append('\n')
    }
    return sb.toString()
}

private class Variant(
    val info: String,
    val uri: String,
    val height: Int,
    val bandwidth: Long,
    val codecs: String
)

private val resRegex = Regex("RESOLUTION=(\\d+)x(\\d+)")
private val bwRegex = Regex("(?<![A-Z-])BANDWIDTH=(\\d+)")
private val codecsRegex = Regex("CODECS=\"([^\"]*)\"")
private const val MAX_HEIGHT = 1080

// Lista principal: en vez de dejar que la TV elija (y se quede en 144p), se entrega solo
// la mejor calidad H.264 de hasta 1080p.
private fun rewriteMaster(base: String, lines: List<String>): String {
    val variants = ArrayList<Variant>()
    val others = ArrayList<String>()
    var i = 0
    while (i < lines.size) {
        val l = lines[i]
        if (l.startsWith("#EXT-X-I-FRAME-STREAM-INF")) {
            i++
            continue
        }
        if (l.startsWith("#EXT-X-STREAM-INF")) {
            var j = i + 1
            while (j < lines.size && (lines[j].isBlank() || lines[j].startsWith("#"))) j++
            if (j < lines.size) {
                val h = resRegex.find(l)?.groupValues?.get(2)?.toIntOrNull() ?: 0
                val bw = bwRegex.find(l)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                val codecs = codecsRegex.find(l)?.groupValues?.get(1) ?: ""
                variants.add(Variant(l, lines[j], h, bw, codecs))
                i = j + 1
                continue
            }
        }
        others.add(l)
        i++
    }
    val h264 = variants.filter { it.codecs.contains("avc1") }
    val pool = if (h264.isNotEmpty()) h264 else variants
    val capped = pool.filter { it.height in 1..MAX_HEIGHT }
    val best = (if (capped.isNotEmpty()) capped else pool)
        .maxWithOrNull(compareBy<Variant>({ it.height }, { it.bandwidth }))
    log(
        "  HLS variantes: " + variants.joinToString(", ") { it.height.toString() + "p" } +
            " -> elegida " + (if (best != null) best.height.toString() + "p" else "ninguna")
    )
    if (best == null) return rewriteLines(base, lines)
    val sb = StringBuilder(rewriteLines(base, others))
    sb.append(best.info).append('\n')
    sb.append(proxyUrl(absolutize(base, best.uri))).append('\n')
    return sb.toString()
}

private fun rewritePlaylist(base: String, text: String): String {
    val lines = text.split("\n").map { it.trimEnd('\r') }
    return if (lines.any { it.startsWith("#EXT-X-STREAM-INF") }) rewriteMaster(base, lines)
    else rewriteLines(base, lines)
}

private fun handleHls(ex: HttpExchange, target: String) {
    val conn = openUpstream(ex, target)
    val code = conn.responseCode
    if (code >= 400) {
        log("hls: YouTube respondió " + code + " para " + target.take(90))
        sendJson(ex, "{\"error\":\"YouTube respondió " + code + " (lista HLS)\"}", 502)
        return
    }
    val ctype = conn.contentType ?: ""
    val maybePlaylist =
        ctype.contains("mpegurl", ignoreCase = true) || target.contains(".m3u8") || target.contains("hls_")
    if (maybePlaylist) {
        val bytes = conn.inputStream.use { it.readBytes() }
        val head = String(bytes, 0, minOf(bytes.size, 16), Charsets.UTF_8)
        if (head.trimStart().startsWith("#EXTM3U")) {
            val out = rewritePlaylist(conn.url.toString(), String(bytes, Charsets.UTF_8))
            send(ex, 200, "application/vnd.apple.mpegurl", out.toByteArray(Charsets.UTF_8))
        } else {
            send(ex, code, if (ctype.isEmpty()) "application/octet-stream" else ctype, bytes)
        }
        return
    }
    pipeUpstream(ex, conn, code, "video/MP2T")
}

private fun handle(ex: HttpExchange) {
    var path = ""
    try {
        path = ex.requestURI.path
        val params = parseQuery(ex.requestURI.rawQuery)
        when (path) {
            "/api/ping" -> sendJson(ex, "{\"ok\":true,\"version\":" + q(VERSION) + "}")
            "/api/home" -> {
                log("tendencias")
                sendJson(ex, homeJson(params["refresh"] == "1"))
            }
            "/api/search" -> {
                log("buscar: " + params["q"])
                sendJson(ex, searchJson(params["q"] ?: ""))
            }
            "/api/video" -> {
                log("abrir: " + params["url"])
                sendJson(ex, videoJson(params["url"] ?: error("falta url"), params["prefer"] == "mp4"))
            }
            "/stream" -> handleStream(ex, params["url"] ?: error("falta url"))
            "/hls" -> handleHls(ex, params["u"] ?: error("falta u"))
            else -> serveStatic(ex, path)
        }
    } catch (e: Throwable) {
        log("ERROR en " + path + ": " + e.javaClass.simpleName + ": " + e.message)
        try {
            sendJson(ex, "{\"error\":" + q(e.javaClass.simpleName + ": " + e.message) + "}", 500)
        } catch (x: Throwable) {
            // la respuesta ya había empezado
        }
    } finally {
        ex.close()
    }
}

private fun localAddresses(): List<String> {
    val out = ArrayList<String>()
    val ifs = NetworkInterface.getNetworkInterfaces()
    while (ifs != null && ifs.hasMoreElements()) {
        val ni = ifs.nextElement()
        if (!ni.isUp || ni.isLoopback) continue
        val addrs = ni.inetAddresses
        while (addrs.hasMoreElements()) {
            val a = addrs.nextElement()
            if (a is java.net.Inet4Address) {
                val host = a.hostAddress
                if (host != null) out.add(host)
            }
        }
    }
    return out
}

fun main(args: Array<String>) {
    val port = args.firstOrNull()?.toIntOrNull() ?: 8787
    NewPipe.init(ServerDownloader())

    val server = HttpServer.create(InetSocketAddress(port), 0)
    server.createContext("/") { ex -> handle(ex) }
    server.executor = Executors.newCachedThreadPool()
    server.start()

    println("==============================================")
    println(" Servidor MiTube $VERSION en marcha")
    println(" En la TV escribe una de estas direcciones:")
    for (ip in localAddresses()) println("    http://$ip:$port")
    println(" (Deja esta ventana abierta mientras veas MiTube)")
    println("==============================================")
}
