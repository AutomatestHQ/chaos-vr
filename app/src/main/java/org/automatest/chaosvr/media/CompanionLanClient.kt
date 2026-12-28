// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import org.automatest.chaosvr.copilot.DualPinSpkiTrustManager
import java.io.File
import java.io.FileOutputStream
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext

data class CompanionPairingConfig(
    val host: String,
    val port: Int,
    val spkiPinHex: String,
    val token: String,
) {
    fun baseUrl(): String = "https://$host:$port"

    fun toPairingUri(): String {
        val h = URLEncoder.encode(host, "UTF-8")
        val p = URLEncoder.encode(spkiPinHex.lowercase(), "UTF-8")
        val t = URLEncoder.encode(token, "UTF-8")
        return "chaosvr://pair?host=$h&port=$port&pin=$p&token=$t"
    }

    companion object {
        fun parsePairingUri(raw: String): CompanionPairingConfig? {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("chaosvr://pair?")) return null
            val query = trimmed.substringAfter("?")
            val params = mutableMapOf<String, String>()
            for (part in query.split("&")) {
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                val k = URLDecoder.decode(part.substring(0, eq), "UTF-8")
                val v = URLDecoder.decode(part.substring(eq + 1), "UTF-8")
                params[k] = v
            }
            val host = params["host"]?.trim().orEmpty()
            val port = params["port"]?.toIntOrNull() ?: return null
            val pin = params["pin"]?.trim()?.lowercase().orEmpty()
            val token = params["token"]?.trim().orEmpty()
            if (host.isEmpty() || port !in 1..65535) return null
            if (pin.length != 64 || !pin.all { it in '0'..'9' || it in 'a'..'f' }) return null
            if (token.length < 16) return null
            return CompanionPairingConfig(host, port, pin, token)
        }
    }
}

data class CompanionMediaItem(
    val id: String,
    val filename: String,
    val title: String,
    val kind: String,
    val extension: String,
    val sizeBytes: Long,
    val stereoMode: CinemaStereoMode,
    val enhanced: Boolean,
    val audioChannels: Int,
    val streamPath: String,
    val downloadPath: String,
    val sha256: String,
)

data class CompanionCatalog(
    val movies: List<CompanionMediaItem>,
    val experiences: List<CompanionMediaItem>,
)

/**
 * Pure TLSv1.3 leaf-SPKI pinned HTTPS client for browsing, streaming, and downloading movies
 * and Top-10 VR experiences from the local Companion Computer. Zero public CA fallback.
 */
class CompanionLanClient(val config: CompanionPairingConfig) {
    private val pinBytes: ByteArray = hexToBytes(config.spkiPinHex)
    private val sslContext: SSLContext = SSLContext.getInstance(DualPinSpkiTrustManager.REQUIRED_TLS_PROTOCOL).apply {
        init(null, arrayOf(DualPinSpkiTrustManager(pinBytes, pinBytes)), null)
    }
    private val hostnameVerifier = HostnameVerifier { hostname, _ ->
        hostname.equals(config.host, ignoreCase = true) ||
            hostname.equals("localhost", ignoreCase = true) ||
            hostname == "127.0.0.1"
    }

    fun openPinnedConnection(path: String, method: String = "GET", rangeHeader: String? = null): HttpsURLConnection {
        val url = URL("${config.baseUrl()}$path")
        val conn = (url.openConnection() as HttpsURLConnection)
        conn.sslSocketFactory = sslContext.socketFactory
        conn.hostnameVerifier = hostnameVerifier
        conn.requestMethod = method
        conn.connectTimeout = 8000
        conn.readTimeout = 20000
        conn.useCaches = false
        conn.setRequestProperty("X-ChaosVR-Token", config.token)
        if (!rangeHeader.isNullOrBlank()) {
            conn.setRequestProperty("Range", rangeHeader)
        }
        return conn
    }

    fun fetchCatalog(): CompanionCatalog {
        val conn = openPinnedConnection("/api/v1/catalog")
        try {
            val code = conn.responseCode
            if (code != 200) {
                throw IllegalStateException("Companion catalog HTTP $code")
            }
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            return parseCatalogJson(body)
        } finally {
            conn.disconnect()
        }
    }

    fun requestEnhance(kind: String, filename: String): Boolean {
        val encoded = URLEncoder.encode(filename, "UTF-8").replace("+", "%20")
        val conn = openPinnedConnection("/api/v1/enhance/$kind/$encoded", method = "POST")
        return try {
            conn.responseCode in 200..202
        } finally {
            conn.disconnect()
        }
    }

    fun downloadFile(
        item: CompanionMediaItem,
        destDir: File,
        onProgress: (percent: Int) -> Unit,
    ): File {
        destDir.mkdirs()
        val safeName = File(item.filename).name
        val destFile = File(destDir, safeName)
        val tmpFile = File(destDir, "$safeName.part")
        val conn = openPinnedConnection(item.downloadPath)
        try {
            val code = conn.responseCode
            if (code != 200) {
                throw IllegalStateException("Download HTTP $code for $safeName")
            }
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: item.sizeBytes
            val md = MessageDigest.getInstance("SHA-256")
            var written = 0L
            var lastPct = -1
            conn.inputStream.use { input ->
                FileOutputStream(tmpFile).use { out ->
                    val buf = ByteArray(128 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        md.update(buf, 0, n)
                        written += n
                        if (total > 0) {
                            val pct = ((written * 100L) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
            }
            if (item.sha256.length == 64) {
                val actualHex = md.digest().joinToString("") { "%02x".format(it) }
                if (!actualHex.equals(item.sha256, ignoreCase = true)) {
                    tmpFile.delete()
                    throw SecurityException("SHA-256 mismatch for $safeName")
                }
            }
            if (!tmpFile.renameTo(destFile)) {
                tmpFile.copyTo(destFile, overwrite = true)
                tmpFile.delete()
            }
            onProgress(100)
            return destFile
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        fun hexToBytes(hex: String): ByteArray {
            val clean = hex.trim()
            require(clean.length % 2 == 0) { "Invalid hex length" }
            return ByteArray(clean.length / 2) { i ->
                clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
        }

        fun parseStereoModeString(mode: String?, filename: String): CinemaStereoMode {
            val key = mode?.trim()?.uppercase().orEmpty()
            return CinemaStereoMode.values().firstOrNull { it.name == key }
                ?: CinemaLibraryManager.detectStereoMode(filename)
        }

        @Suppress("UNCHECKED_CAST")
        fun parseCatalogJson(json: String): CompanionCatalog {
            val root = MiniJson.parse(json) as? Map<String, Any?> ?: return CompanionCatalog(emptyList(), emptyList())
            val movies = parseItemList(root["movies"] as? List<Any?>, "movies")
            val experiences = parseItemList(root["experiences"] as? List<Any?>, "experiences")
            return CompanionCatalog(movies, experiences)
        }

        @Suppress("UNCHECKED_CAST")
        private fun parseItemList(list: List<Any?>?, defaultKind: String): List<CompanionMediaItem> {
            if (list == null) return emptyList()
            val out = mutableListOf<CompanionMediaItem>()
            for (raw in list) {
                val obj = raw as? Map<String, Any?> ?: continue
                val filename = obj["filename"]?.toString()?.takeIf { it.isNotBlank() } ?: continue
                val streamPath = obj["stream_path"]?.toString().orEmpty()
                val downloadPath = obj["download_path"]?.toString().orEmpty().ifEmpty { streamPath }
                out += CompanionMediaItem(
                    id = obj["id"]?.toString().orEmpty().ifEmpty { filename },
                    filename = filename,
                    title = obj["title"]?.toString().orEmpty().ifEmpty { filename },
                    kind = obj["kind"]?.toString().orEmpty().ifEmpty { defaultKind },
                    extension = obj["extension"]?.toString().orEmpty(),
                    sizeBytes = (obj["size_bytes"] as? Number)?.toLong() ?: 0L,
                    stereoMode = parseStereoModeString(obj["stereo_mode"]?.toString(), filename),
                    enhanced = (obj["enhanced"] as? Boolean) ?: false,
                    audioChannels = (obj["audio_channels"] as? Number)?.toInt() ?: 0,
                    streamPath = streamPath,
                    downloadPath = downloadPath,
                    sha256 = obj["sha256"]?.toString().orEmpty(),
                )
            }
            return out
        }
    }
}

/**
 * Minimal pure-Kotlin RFC 8259 JSON parser (avoids Android org.json stub failures in JVM unit tests).
 */
internal class MiniJson private constructor(private val s: String) {
    private var i = 0

    private fun skipWs() {
        while (i < s.length && s[i] in " \t\r\n") i++
    }

    private fun parseValue(): Any? {
        skipWs()
        if (i >= s.length) return null
        return when (s[i]) {
            '{' -> parseObject()
            '[' -> parseArray()
            '"' -> parseString()
            't' -> {
                i += 4
                true
            }
            'f' -> {
                i += 5
                false
            }
            'n' -> {
                i += 4
                null
            }
            else -> parseNumber()
        }
    }

    private fun parseObject(): Map<String, Any?> {
        val map = LinkedHashMap<String, Any?>()
        i++ // '{'
        skipWs()
        if (i < s.length && s[i] == '}') {
            i++
            return map
        }
        while (i < s.length) {
            skipWs()
            val key = parseString()
            skipWs()
            if (i < s.length && s[i] == ':') i++
            map[key] = parseValue()
            skipWs()
            if (i < s.length && s[i] == ',') {
                i++
                continue
            }
            if (i < s.length && s[i] == '}') i++
            break
        }
        return map
    }

    private fun parseArray(): List<Any?> {
        val list = ArrayList<Any?>()
        i++ // '['
        skipWs()
        if (i < s.length && s[i] == ']') {
            i++
            return list
        }
        while (i < s.length) {
            list += parseValue()
            skipWs()
            if (i < s.length && s[i] == ',') {
                i++
                continue
            }
            if (i < s.length && s[i] == ']') i++
            break
        }
        return list
    }

    private fun parseString(): String {
        val sb = StringBuilder()
        i++ // '"'
        while (i < s.length) {
            val c = s[i++]
            if (c == '"') break
            if (c == '\\' && i < s.length) {
                when (val esc = s[i++]) {
                    '"', '\\', '/' -> sb.append(esc)
                    'b' -> sb.append('\b')
                    'f' -> sb.append('\u000C')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    'u' -> {
                        if (i + 4 <= s.length) {
                            sb.append(s.substring(i, i + 4).toInt(16).toChar())
                            i += 4
                        }
                    }
                    else -> sb.append(esc)
                }
            } else {
                sb.append(c)
            }
        }
        return sb.toString()
    }

    private fun parseNumber(): Number {
        val start = i
        if (i < s.length && s[i] == '-') i++
        while (i < s.length && s[i].isDigit()) i++
        var isFloat = false
        if (i < s.length && s[i] == '.') {
            isFloat = true
            i++
            while (i < s.length && s[i].isDigit()) i++
        }
        if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
            isFloat = true
            i++
            if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
            while (i < s.length && s[i].isDigit()) i++
        }
        val tok = s.substring(start, i)
        return if (isFloat) tok.toDouble() else tok.toLong()
    }

    companion object {
        fun parse(raw: String): Any? = MiniJson(raw).parseValue()
    }
}
