// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import org.automatest.chaosvr.copilot.DualPinSpkiTrustManager
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.TrustManagerFactory

data class CompanionPairingConfig(
    val host: String,
    val port: Int,
    val spkiPinHex: String,
    val token: String,
    val tunnelUrl: String? = null,
    val relayUrl: String? = null,
) {
    fun baseUrl(): String = "https://$host:$port"

    fun normalizedTunnelUrl(): String? = validateTunnelUrl(tunnelUrl)

    fun normalizedRelayUrl(): String? = validateTunnelUrl(relayUrl)

    /**
     * Returns the user-facing endpoint label: prefers the saved Internet tunnel hostname
     * when connected via Internet or when transport is not yet established (offline/connecting),
     * and shows the LAN host:port when actively connected over LAN or when no tunnel is saved.
     */
    fun displayEndpointLabel(activeTransport: String? = null): String {
        val tunnelHost = normalizedTunnelUrl()?.removePrefix("https://")?.trimEnd('/')
        if (tunnelHost != null && (activeTransport.isNullOrBlank() || activeTransport.equals("Internet", ignoreCase = true))) {
            return tunnelHost
        }
        return "$host:$port"
    }

    fun toPairingUri(): String {
        val h = URLEncoder.encode(host, "UTF-8")
        val p = URLEncoder.encode(spkiPinHex.lowercase(), "UTF-8")
        val t = URLEncoder.encode(token, "UTF-8")
        val sb = StringBuilder("chaosvr://pair?host=$h&port=$port&pin=$p&token=$t")
        normalizedTunnelUrl()?.let { sb.append("&tunnel=").append(URLEncoder.encode(it, "UTF-8")) }
        normalizedRelayUrl()?.let { sb.append("&relay=").append(URLEncoder.encode(it, "UTF-8")) }
        return sb.toString()
    }

    companion object {
        const val PREFS_NAME = "chaos_vr_companion"
        const val PREF_KEY_PAIRING_URI = "pairing_uri"
        const val PREF_KEY_MANUAL_UNPAIRED = "manual_unpaired"

        /**
         * Decides startup pairing state without silently re-importing owner-companion.uri
         * after an explicit unpair (manualUnpaired = true).
         */
        fun resolveStartupPairing(
            savedUri: String?,
            manualUnpaired: Boolean,
            loadSealedAsset: () -> CompanionPairingConfig?,
        ): Pair<CompanionPairingConfig?, Boolean> {
            if (manualUnpaired) return null to false
            if (!savedUri.isNullOrBlank()) {
                return parsePairingUri(savedUri) to false
            }
            val sealed = loadSealedAsset() ?: return null to false
            return sealed to true
        }

        fun validateTunnelUrl(raw: String?): String? {
            if (raw == null) return null
            if (raw.any { ch -> ch.code < 32 || ch.code in 0x7F..0x9F || ch == '\u2028' || ch == '\u2029' || ch == '\\' }) {
                return null
            }
            val cleaned = raw.trim().trimEnd('/')
            if (cleaned.isEmpty()) return null
            if (!cleaned.startsWith("https://", ignoreCase = true)) return null
            if ('?' in cleaned || '#' in cleaned || cleaned.any { it.isWhitespace() }) return null
            return try {
                val u = URL(cleaned)
                if (!u.protocol.equals("https", ignoreCase = true)) return null
                if (u.host.isNullOrBlank() || u.userInfo != null) return null
                if (!u.path.isNullOrEmpty()) return null
                if (!u.query.isNullOrEmpty() || !u.ref.isNullOrEmpty()) return null
                if (u.port != -1 && u.port !in 1..65535) return null
                val portSuffix = if (u.port > 0 && u.port != 443) ":${u.port}" else ""
                "https://${u.host.lowercase()}$portSuffix"
            } catch (_: Throwable) {
                null
            }
        }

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
            val rawTunnel = params["tunnel"]?.trim()
            if (rawTunnel != null && rawTunnel.isNotEmpty() && validateTunnelUrl(rawTunnel) == null) return null
            val cleanTunnel = validateTunnelUrl(rawTunnel)
            val rawRelay = params["relay"]?.trim()
            if (rawRelay != null && rawRelay.isNotEmpty() && validateTunnelUrl(rawRelay) == null) return null
            val cleanRelay = validateTunnelUrl(rawRelay)
            if (host.isEmpty() || port !in 1..65535) return null
            if (pin.length != 64 || !pin.all { it in '0'..'9' || it in 'a'..'f' }) return null
            if (token.length < 16) return null
            return CompanionPairingConfig(host, port, pin, token, cleanTunnel, cleanRelay)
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
    val thumbPath: String = "",
    val videoCodec: String = "",
    val rotationDeg: Int = 0,
    val hdrFormat: String = "",
    val recommendedMode: String = "direct",
    val streamRemuxPath: String = "",
    val streamTranscodePath: String = "",
    val audioTracks: List<CompanionTrackInfo> = emptyList(),
    val subtitleTracks: List<CompanionSubtitleTrackInfo> = emptyList(),
    val chapters: List<CompanionChapterInfo> = emptyList(),
)

data class CompanionCatalog(
    val movies: List<CompanionMediaItem>,
    val experiences: List<CompanionMediaItem>,
)

/**
 * Dual-transport zero-trust TLSv1.3 client:
 * - LAN transport: leaf-SPKI pinned DualPinSpkiTrustManager (zero public CA fallback, 2.5s fast probe).
 * - Internet tunnel transport (when tunnelUrl is set): standard TLSv1.3 scoped strictly to this client
 *   plus mandatory constant-time X-ChaosVR-Server-Proof HMAC-SHA256 bound to (token, spkiPinHex, nonce, path).
 */
class CompanionLanClient(val config: CompanionPairingConfig) {
    private val pinBytes: ByteArray = hexToBytes(config.spkiPinHex)
    private val nonceRng = SecureRandom()
    private val lanSslContext: SSLContext = SSLContext.getInstance(DualPinSpkiTrustManager.REQUIRED_TLS_PROTOCOL).apply {
        init(null, arrayOf(DualPinSpkiTrustManager(pinBytes, pinBytes)), null)
    }
    private val tunnelSslContext: SSLContext? = config.normalizedTunnelUrl()?.let {
        createTunnelSslContext()
    }
    private val lanHostnameVerifier = HostnameVerifier { hostname, _ ->
        hostname.equals(config.host, ignoreCase = true) ||
            hostname.equals("localhost", ignoreCase = true) ||
            hostname == "127.0.0.1"
    }
    private val transportLock = Any()
    @Volatile private var preferTunnel: Boolean = false
    @Volatile private var cellularTransportActive: Boolean = false
    private var lastLanFailureMs: Long? = null
    @Volatile var lastFailoverDiagnostic: String? = null
        private set
    internal var sleepFn: (Long) -> Unit = { ms -> Thread.sleep(ms) }
    internal var clockMs: () -> Long = { System.nanoTime() / 1_000_000L }
    internal var lanRetryCooldownMs: Long = DEFAULT_LAN_RETRY_COOLDOWN_MS
    internal var connectionFactory: (URL) -> HttpsURLConnection = { url ->
        url.openConnection() as HttpsURLConnection
    }

    fun activeTransportLabel(): String = if (preferTunnel && tunnelSslContext != null) "Internet" else "LAN"

    fun isUsingTunnel(): Boolean = preferTunnel && tunnelSslContext != null

    /**
     * Adjusts LAN vs Internet tunnel transport preference immediately when Android reports a
     * network interface switch (e.g. Wi-Fi <-> 5G cellular).
     */
    fun onNetworkTransportChanged(isCellular: Boolean) = synchronized(transportLock) {
        cellularTransportActive = isCellular
        if (isCellular && tunnelSslContext != null) {
            preferTunnel = true
            lastLanFailureMs = clockMs()
        } else {
            preferTunnel = false
            lastLanFailureMs = null
        }
    }

    private fun claimTryLanFirst(nowMs: Long): Pair<Boolean, Boolean> = synchronized(transportLock) {
        if (!preferTunnel) return true to false
        val failedAt = lastLanFailureMs ?: return true to true
        if (nowMs - failedAt >= lanRetryCooldownMs) {
            // Claim this cooldown probe window so concurrent readers do not stampede LAN probes.
            lastLanFailureMs = nowMs
            return true to true
        }
        return false to true
    }

    private fun recordLanHealthy() = synchronized(transportLock) {
        preferTunnel = false
        lastLanFailureMs = null
    }

    private fun recordLanFailure(nowMs: Long) = synchronized(transportLock) {
        preferTunnel = true
        lastLanFailureMs = nowMs
    }

    private fun resetToLanPreferred() = synchronized(transportLock) {
        preferTunnel = false
        lastLanFailureMs = null
    }

    private fun nextNonceHex(): String {
        val buf = ByteArray(16)
        nonceRng.nextBytes(buf)
        return buf.joinToString("") { "%02x".format(it) }
    }

    private fun openSingleConnection(
        base: String,
        path: String,
        useTunnel: Boolean,
        method: String,
        rangeHeader: String?,
        nonce: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int = DEFAULT_STREAM_READ_TIMEOUT_MS,
    ): HttpsURLConnection {
        val url = URL("$base$path")
        val conn = connectionFactory(url)
        if (useTunnel) {
            conn.sslSocketFactory = requireNotNull(tunnelSslContext).socketFactory
            conn.hostnameVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
        } else {
            conn.sslSocketFactory = lanSslContext.socketFactory
            conn.hostnameVerifier = lanHostnameVerifier
        }
        conn.requestMethod = method
        conn.connectTimeout = connectTimeoutMs
        conn.readTimeout = readTimeoutMs
        conn.useCaches = false
        conn.instanceFollowRedirects = false
        conn.setRequestProperty("X-ChaosVR-Token", config.token)
        conn.setRequestProperty("X-ChaosVR-Nonce", nonce)
        if (!rangeHeader.isNullOrBlank()) {
            conn.setRequestProperty("Range", rangeHeader)
        }
        return conn
    }

    private fun verifyTunnelProofOrThrow(conn: HttpsURLConnection, nonce: String, pathOnly: String) {
        val proof = conn.getHeaderField("X-ChaosVR-Server-Proof").orEmpty().trim().lowercase()
        val spki = conn.getHeaderField("X-ChaosVR-SPKI").orEmpty().trim().lowercase()
        if (proof.isEmpty() || !MessageDigest.isEqual(
                spki.toByteArray(Charsets.US_ASCII),
                config.spkiPinHex.lowercase().toByteArray(Charsets.US_ASCII),
            )
        ) {
            throw SecurityException("FAIL-CLOSED: missing or mismatched tunnel SPKI identity header")
        }
        if (!verifyServerProof(config.token, config.spkiPinHex, nonce, pathOnly, proof)) {
            throw SecurityException("FAIL-CLOSED: invalid tunnel X-ChaosVR-Server-Proof HMAC")
        }
    }

    private fun openTunnelVerifiedOrThrow(
        tunnelBase: String,
        path: String,
        pathOnly: String,
        method: String,
        rangeHeader: String?,
        connectTimeoutMs: Int = DEFAULT_TUNNEL_CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = DEFAULT_STREAM_READ_TIMEOUT_MS,
    ): Pair<HttpsURLConnection, Int> {
        val tunnelNonce = nextNonceHex()
        val tConn = openSingleConnection(
            tunnelBase,
            path,
            true,
            method,
            rangeHeader,
            tunnelNonce,
            connectTimeoutMs,
            readTimeoutMs,
        )
        try {
            val code = tConn.responseCode
            if (code in 200..399) {
                verifyTunnelProofOrThrow(tConn, tunnelNonce, pathOnly)
            }
            return tConn to code
        } catch (err: Throwable) {
            tConn.disconnect()
            throw err
        }
    }

    fun openPinnedConnection(path: String, method: String = "GET", rangeHeader: String? = null): HttpsURLConnection {
        return openAuthenticatedConnection(path, method, rangeHeader).first
    }

    internal fun openAuthenticatedConnection(
        path: String,
        method: String = "GET",
        rangeHeader: String? = null,
        tunnelConnectTimeoutMs: Int = DEFAULT_TUNNEL_CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = DEFAULT_STREAM_READ_TIMEOUT_MS,
        forceProbeLanFirst: Boolean = false,
    ): Pair<HttpsURLConnection, Boolean> {
        val tunnelBase = config.normalizedTunnelUrl()
        val pathOnly = path.substringBefore("?")
        if (tunnelBase == null) {
            val lanNonce = nextNonceHex()
            val lanConn = openSingleConnection(
                config.baseUrl(),
                path,
                false,
                method,
                rangeHeader,
                lanNonce,
                DEFAULT_LAN_ONLY_CONNECT_TIMEOUT_MS,
                readTimeoutMs,
            )
            return lanConn to false
        }

        val (tryLanFirst, wasPreferTunnel) = if (forceProbeLanFirst) {
            true to preferTunnel
        } else {
            claimTryLanFirst(clockMs())
        }
        if (tryLanFirst) {
            val lanNonce = nextNonceHex()
            val lanConn = openSingleConnection(
                config.baseUrl(),
                path,
                false,
                method,
                rangeHeader,
                lanNonce,
                DEFAULT_LAN_CONNECT_TIMEOUT_MS,
                readTimeoutMs,
            )
            var lanFailureTag: String? = null
            try {
                lanConn.connect()
                val code = lanConn.responseCode
                if (code !in 500..599) {
                    recordLanHealthy()
                    if (wasPreferTunnel) {
                        lastFailoverDiagnostic = "Internet->LAN [Recovered]"
                    }
                    return lanConn to false
                }
                lanFailureTag = "[Http$code]"
                lanConn.disconnect()
            } catch (sec: SecurityException) {
                lanConn.disconnect()
                throw sec
            } catch (err: Throwable) {
                // LAN transport or foreign-WiFi SPKI mismatch falls over to Tunnel, which still
                // fails closed on TLS cert + constant-time X-ChaosVR-Server-Proof HMAC verification.
                lanConn.disconnect()
                lanFailureTag = redactedErrorTag(err)
            }
            val (tConn, tCode) = try {
                openTunnelVerifiedOrThrow(
                    tunnelBase,
                    path,
                    pathOnly,
                    method,
                    rangeHeader,
                    tunnelConnectTimeoutMs,
                    readTimeoutMs,
                )
            } catch (err: Throwable) {
                if (isTlsSecurityFailure(err)) {
                    resetToLanPreferred()
                }
                throw err
            }
            if (tCode !in 500..599) {
                recordLanFailure(clockMs())
                lastFailoverDiagnostic = "LAN->Internet $lanFailureTag"
            } else {
                lastFailoverDiagnostic = "LAN->Internet $lanFailureTag [Http$tCode]"
            }
            return tConn to true
        }

        var tunnelFailureTag: String? = null
        try {
            val (tConn, code) = openTunnelVerifiedOrThrow(
                tunnelBase,
                path,
                pathOnly,
                method,
                rangeHeader,
                tunnelConnectTimeoutMs,
                readTimeoutMs,
            )
            if (code !in 500..599) {
                return tConn to true
            }
            tunnelFailureTag = "[Http$code]"
            tConn.disconnect()
        } catch (err: Throwable) {
            // Fail closed on tunnel TLS identity or SPKI/HMAC proof violations without falling back.
            if (isTlsSecurityFailure(err)) {
                throw err
            }
            tunnelFailureTag = redactedErrorTag(err)
        }

        // Bidirectional failover: Tunnel failed (transport error or 5xx) -> probe LAN immediately.
        val lanNonce = nextNonceHex()
        val lanConn = openSingleConnection(
            config.baseUrl(),
            path,
            false,
            method,
            rangeHeader,
            lanNonce,
            DEFAULT_LAN_CONNECT_TIMEOUT_MS,
            readTimeoutMs,
        )
        try {
            lanConn.connect()
            val lanCode = lanConn.responseCode
            if (lanCode !in 500..599) {
                recordLanHealthy()
                lastFailoverDiagnostic = "Internet->LAN $tunnelFailureTag"
                return lanConn to false
            }
            recordLanFailure(clockMs())
            lastFailoverDiagnostic = "Internet->LAN $tunnelFailureTag [Http$lanCode]"
            return lanConn to false
        } catch (sec: SecurityException) {
            lanConn.disconnect()
            throw sec
        } catch (err: Throwable) {
            lanConn.disconnect()
            recordLanFailure(clockMs())
            lastFailoverDiagnostic = "Internet->LAN $tunnelFailureTag ${redactedErrorTag(err)}"
            throw err
        }
    }

    data class CatalogRecoveryResult(
        val catalog: CompanionCatalog,
        val updatedConfig: CompanionPairingConfig? = null,
        val updatedClient: CompanionLanClient? = null,
    )

    internal fun shouldPollBeaconOnError(err: Throwable): Boolean =
        err is IOException && err !is SSLException && !isTlsSecurityFailure(err)

    fun fetchCatalogWithBeaconRecovery(
        maxRetries: Int = 2,
        beaconLookup: (CompanionPairingConfig) -> EncryptedRendezvousBeacon.BeaconPayload? = { cfg ->
            EncryptedRendezvousBeacon.pollLatestBeacon(
                token = cfg.token,
                spkiPinHex = cfg.spkiPinHex,
                currentTunnelUrl = cfg.normalizedTunnelUrl(),
                relayUrl = cfg.normalizedRelayUrl() ?: EncryptedRendezvousBeacon.DEFAULT_RELAY_URL,
            )
        },
        clientBuilder: (CompanionPairingConfig) -> CompanionLanClient = { cfg ->
            CompanionLanClient(cfg)
        },
    ): CatalogRecoveryResult {
        try {
            return CatalogRecoveryResult(fetchCatalog(maxRetries = maxRetries))
        } catch (err: Throwable) {
            if (!shouldPollBeaconOnError(err)) throw err
            val beacon = try {
                beaconLookup(config)
            } catch (_: Throwable) {
                null
            } ?: throw err
            val currentTunnel = config.normalizedTunnelUrl()
            val newTunnel = CompanionPairingConfig.validateTunnelUrl(beacon.url) ?: throw err
            if (newTunnel == currentTunnel) throw err
            val updatedCfg = config.copy(tunnelUrl = newTunnel)
            val retryClient = clientBuilder(updatedCfg)
            if (cellularTransportActive) {
                retryClient.onNetworkTransportChanged(true)
            }
            val retryCatalog = retryClient.fetchCatalog(maxRetries = 1)
            return CatalogRecoveryResult(
                catalog = retryCatalog,
                updatedConfig = updatedCfg,
                updatedClient = retryClient,
            )
        }
    }

    fun fetchCatalog(maxRetries: Int = 2): CompanionCatalog {
        return withTransientRetry(maxRetries = maxRetries, sleepFn = sleepFn) { _ ->
            val (conn, usedTunnel) = openAuthenticatedConnection(
                path = "/api/v1/catalog",
                tunnelConnectTimeoutMs = DEFAULT_TUNNEL_CONNECT_TIMEOUT_MS,
                readTimeoutMs = DEFAULT_TUNNEL_PROBE_READ_TIMEOUT_MS,
                forceProbeLanFirst = !cellularTransportActive,
            )
            try {
                val code = conn.responseCode
                if (code == 530 || (usedTunnel && code in EXPIRED_TUNNEL_HTTP_CODES)) {
                    throw ExpiredTunnelHttpException(code)
                }
                if (code in 500..599) {
                    throw IOException("Transient companion catalog HTTP $code")
                }
                if (code != 200) {
                    throw IllegalStateException("Companion catalog HTTP $code")
                }
                val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                parseCatalogJson(body)
            } finally {
                conn.disconnect()
            }
        }
    }

    fun requestEnhance(kind: String, filename: String): Boolean {
        val encoded = URLEncoder.encode(filename, "UTF-8").replace("+", "%20")
        val (conn, _) = openAuthenticatedConnection("/api/v1/enhance/$kind/$encoded", method = "POST")
        return try {
            conn.responseCode in 200..202
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Fetches an authenticated single-eye 16:9 JPEG poster from `/api/v1/thumb/<kind>/<file>`,
     * enforcing full LAN SPKI pin / Tunnel HMAC server proof and a strict byte cap (default 512 KB).
     */
    /**
     * Opens an authenticated chunked stream (/api/v1/stream/...) over pinned TLSv1.3 / HMAC-verified tunnel.
     * Caller owns closing the returned InputStream and disconnecting the HttpsURLConnection.
     */
    fun openPinnedStream(streamPath: String): Pair<HttpsURLConnection, java.io.InputStream> {
        require(MediaPlaybackPolicy.isValidRemoteStreamPath(streamPath)) { "Invalid stream path" }
        val (conn, _) = openAuthenticatedConnection(streamPath)
        val code = try {
            conn.responseCode
        } catch (err: Throwable) {
            conn.disconnect()
            throw err
        }
        if (code != 200 && code != 206) {
            conn.disconnect()
            throw IOException("Stream HTTP $code")
        }
        return try {
            conn to conn.inputStream
        } catch (err: Throwable) {
            conn.disconnect()
            throw err
        }
    }

    /**
     * Fetches an authenticated UTF-8 WebVTT subtitle payload from /api/v1/subtitle/<kind>/<file>/<ref>,
     * enforcing full LAN SPKI pin / Tunnel HMAC proof and strict size cap.
     */
    fun fetchSubtitleWebVtt(subtitlePath: String, maxBytes: Int = MAX_SUBTITLE_BYTES): String {
        require(MediaPlaybackPolicy.isValidRemoteSubtitlePath(subtitlePath)) { "Invalid subtitle path" }
        require(maxBytes in 1..MAX_SUBTITLE_BYTES) { "Invalid subtitle cap" }
        val (conn, _) = openAuthenticatedConnection(subtitlePath)
        try {
            val code = conn.responseCode
            if (code != 200) {
                throw IOException("Subtitle HTTP $code")
            }
            val declared = conn.contentLengthLong
            if (declared > maxBytes.toLong()) {
                throw IOException("Subtitle exceeded cap: $declared > $maxBytes")
            }
            val out = java.io.ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > maxBytes) {
                        throw IOException("Subtitle stream exceeded cap: $maxBytes")
                    }
                    out.write(buf, 0, n)
                }
            }
            return out.toByteArray().toString(Charsets.UTF_8)
        } finally {
            conn.disconnect()
        }
    }

    fun fetchThumbnailBytes(thumbPath: String, maxBytes: Int = MAX_THUMB_BYTES): ByteArray {
        require(isValidRemoteThumbPath(thumbPath)) { "Invalid thumbnail path" }
        require(maxBytes in 1..MAX_THUMB_BYTES) { "Invalid thumbnail cap" }
        val (conn, _) = openAuthenticatedConnection(thumbPath)
        try {
            val code = conn.responseCode
            if (code != 200) {
                throw IOException("Thumbnail HTTP $code")
            }
            val declared = conn.contentLengthLong
            if (declared > maxBytes.toLong()) {
                throw IOException("Thumbnail exceeded cap: $declared > $maxBytes")
            }
            val out = java.io.ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > maxBytes) {
                        throw IOException("Thumbnail stream exceeded cap: $maxBytes")
                    }
                    out.write(buf, 0, n)
                }
            }
            val bytes = out.toByteArray()
            if (bytes.isEmpty()) {
                throw IOException("Empty thumbnail response")
            }
            return bytes
        } finally {
            conn.disconnect()
        }
    }

    fun downloadFile(
        item: CompanionMediaItem,
        destDir: File,
        onProgress: (percent: Int) -> Unit,
    ): File {
        var lastPct = -1
        return downloadFileWithProgress(item, destDir) { snap ->
            if ((snap.totalBytes > 0L || snap.percent == 100) && snap.percent != lastPct) {
                lastPct = snap.percent
                onProgress(snap.percent)
            }
        }
    }

    fun downloadFileWithProgress(
        item: CompanionMediaItem,
        destDir: File,
        onProgressSnapshot: (DownloadProgressSnapshot) -> Unit,
    ): File {
        destDir.mkdirs()
        val safeName = File(item.filename).name
        require(
            safeName.isNotEmpty() &&
                safeName != "." &&
                safeName != ".." &&
                !safeName.endsWith(".part", ignoreCase = true),
        ) {
            "Invalid download filename"
        }
        if (item.sha256.isNotBlank() &&
            (item.sha256.length != 64 || !item.sha256.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' })
        ) {
            throw SecurityException("Invalid SHA-256 metadata for $safeName")
        }
        val destFile = File(destDir, safeName)
        val tmpPrefix = safeName.take(32).padEnd(3, '_')
        val tmpFile = File.createTempFile("$tmpPrefix.", ".part", destDir)
        val (conn, _) = try {
            openAuthenticatedConnection(item.downloadPath)
        } catch (err: Throwable) {
            tmpFile.delete()
            throw err
        }
        var promoted = false
        try {
            val code = conn.responseCode
            if (code in 500..599) {
                throw IOException("Transient download HTTP $code for $safeName")
            }
            if (code != 200) {
                throw IllegalStateException("Download HTTP $code for $safeName")
            }
            val headerLen = conn.contentLengthLong
            if (headerLen > 0L && item.sizeBytes > 0L && headerLen != item.sizeBytes) {
                throw IOException("Download size mismatch for $safeName: header=$headerLen catalog=${item.sizeBytes}")
            }
            val total = when {
                item.sizeBytes > 0L -> item.sizeBytes
                headerLen > 0L -> headerLen
                else -> -1L
            }
            val md = MessageDigest.getInstance("SHA-256")
            var written = 0L
            var lastPct: Int? = 0
            var lastEmitMs: Long? = clockMs()
            onProgressSnapshot(
                DownloadProgressSnapshot(
                    bytesDownloaded = 0L,
                    totalBytes = total,
                    percent = 0,
                    title = item.title,
                    kind = item.kind,
                ),
            )
            conn.inputStream.use { input ->
                FileOutputStream(tmpFile).use { out ->
                    val buf = ByteArray(128 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        written += n
                        if (total > 0L && written > total) {
                            throw IOException("Oversized download for $safeName: exceeded $total bytes")
                        }
                        out.write(buf, 0, n)
                        md.update(buf, 0, n)
                        val pct = if (total > 0L) {
                            ((written * 100L) / total).toInt().coerceIn(0, 99)
                        } else {
                            -1
                        }
                        val nowMs = clockMs()
                        if (DownloadProgressFormatter.shouldEmit(lastPct, lastEmitMs, pct, nowMs)) {
                            lastPct = pct
                            lastEmitMs = nowMs
                            onProgressSnapshot(
                                DownloadProgressSnapshot(
                                    bytesDownloaded = written,
                                    totalBytes = total,
                                    percent = if (pct >= 0) pct else 0,
                                    title = item.title,
                                    kind = item.kind,
                                ),
                            )
                        }
                    }
                    out.flush()
                    try {
                        out.fd.sync()
                    } catch (_: Throwable) {
                    }
                }
            }
            if (written <= 0L) {
                throw IOException("Empty download for $safeName")
            }
            if (total > 0L && written != total) {
                throw IOException("Incomplete download for $safeName: wrote $written of $total bytes")
            }
            if (item.sha256.length == 64) {
                val actualHex = md.digest().joinToString("") { "%02x".format(it) }
                if (!actualHex.equals(item.sha256, ignoreCase = true)) {
                    throw SecurityException("SHA-256 mismatch for $safeName")
                }
            }
            promotePartFile(tmpFile, destFile)
            promoted = true
            onProgressSnapshot(
                DownloadProgressSnapshot(
                    bytesDownloaded = written,
                    totalBytes = if (total > 0L) total else written,
                    percent = 100,
                    title = item.title,
                    kind = item.kind,
                ),
            )
            return destFile
        } catch (err: Throwable) {
            tmpFile.delete()
            throw err
        } finally {
            if (!promoted && tmpFile.exists()) {
                tmpFile.delete()
            }
            conn.disconnect()
        }
    }

    internal class ExpiredTunnelHttpException(val statusCode: Int) :
        IOException("Expired tunnel HTTP $statusCode")

    companion object {
        const val DEFAULT_LAN_RETRY_COOLDOWN_MS = 30_000L
        const val DEFAULT_LAN_CONNECT_TIMEOUT_MS = 2_500
        const val DEFAULT_LAN_ONLY_CONNECT_TIMEOUT_MS = 8_000
        const val DEFAULT_TUNNEL_CONNECT_TIMEOUT_MS = 3_500
        const val DEFAULT_TUNNEL_PROBE_READ_TIMEOUT_MS = 5_000
        const val DEFAULT_STREAM_READ_TIMEOUT_MS = 25_000
        const val MAX_THUMB_BYTES = 512 * 1024
        const val MAX_SUBTITLE_BYTES = 2 * 1024 * 1024
        val EXPIRED_TUNNEL_HTTP_CODES: Set<Int> = setOf(502, 504, 521, 522, 523, 524, 530)
        internal val DEFAULT_RETRY_BACKOFF_MS = longArrayOf(150L, 350L)

        fun isValidRemoteThumbPath(thumbPath: String): Boolean {
            if (!thumbPath.startsWith("/api/v1/thumb/")) return false
            if (thumbPath.contains('?') || thumbPath.contains('#') || thumbPath.contains('\\') ||
                thumbPath.contains("..") || thumbPath.any { it.code < 32 }
            ) {
                return false
            }
            val decoded = try {
                URLDecoder.decode(thumbPath, "UTF-8")
            } catch (_: Throwable) {
                return false
            }
            if (!decoded.startsWith("/api/v1/thumb/") || decoded.contains('%') ||
                decoded.contains('?') || decoded.contains('#') || decoded.contains('\\') ||
                decoded.contains("..") || decoded.any { it.code < 32 }
            ) {
                return false
            }
            val parts = decoded.substringAfter("/api/v1/thumb/").split('/')
            return parts.size == 2 &&
                (parts[0] == "movies" || parts[0] == "experiences") &&
                parts[1].isNotBlank() &&
                !parts[1].startsWith('.')
        }

        /**
         * Returns [x, y, width, height] for extracting a single eye from SBS/OU frames.
         */
        fun singleEyeCropBounds(srcWidth: Int, srcHeight: Int, stereoMode: CinemaStereoMode): IntArray {
            val w = srcWidth.coerceAtLeast(1)
            val h = srcHeight.coerceAtLeast(1)
            return when (stereoMode) {
                CinemaStereoMode.VR360_SBS,
                CinemaStereoMode.VR180_SBS,
                CinemaStereoMode.HALF_SBS,
                CinemaStereoMode.FULL_SBS -> intArrayOf(0, 0, (w / 2).coerceAtLeast(1), h)
                CinemaStereoMode.VR360_OU,
                CinemaStereoMode.HALF_OU,
                CinemaStereoMode.FULL_OU -> intArrayOf(0, 0, w, (h / 2).coerceAtLeast(1))
                else -> intArrayOf(0, 0, w, h)
            }
        }

        fun thumbCacheKey(sourceId: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(sourceId.toByteArray(Charsets.UTF_8))
            return digest.take(12).joinToString("") { "%02x".format(it) }
        }

        fun redactedErrorTag(err: Throwable): String {
            val simple = err.javaClass.simpleName.ifBlank { "Error" }
            return "[$simple]"
        }

        internal fun promotePartFile(tmpFile: File, destFile: File) {
            try {
                Files.move(
                    tmpFile.toPath(),
                    destFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
                return
            } catch (_: AtomicMoveNotSupportedException) {
            }
            try {
                Files.move(
                    tmpFile.toPath(),
                    destFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
                return
            } catch (_: Throwable) {
            }
            if (!tmpFile.renameTo(destFile)) {
                throw IOException("Failed to atomically promote download ${destFile.name}")
            }
        }

        /**
         * Builds the isolated TLSv1.3 SSLContext for the Internet Tunnel.
         * Explicitly loads Android's read-only system trust store ("AndroidCAStore") so
         * Conscrypt's NetworkSecurityConfigProvider does not return 0 trust anchors from the
         * app's COPPA zero-egress network_security_config.xml (<trust-anchors />).
         * Falls back to null (JVM cacerts) only on non-Android host JVMs.
         */
        internal fun createTunnelSslContext(): SSLContext {
            val caStore = try {
                java.security.KeyStore.getInstance("AndroidCAStore").apply { load(null) }
            } catch (_: Throwable) {
                null
            }
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
                init(caStore)
            }
            return SSLContext.getInstance(DualPinSpkiTrustManager.REQUIRED_TLS_PROTOCOL).apply {
                init(null, tmf.trustManagers, null)
            }
        }

        internal fun isTlsSecurityFailure(err: Throwable): Boolean =
            err is SecurityException || err is SSLHandshakeException || err is SSLPeerUnverifiedException

        /**
         * Retries transient I/O / 5xx failures up to maxRetries with bounded backoff while
         * failing closed immediately on SecurityException / TLS handshake or peer verification errors.
         */
        internal fun <T> withTransientRetry(
            maxRetries: Int = 2,
            sleepFn: (Long) -> Unit = { ms -> Thread.sleep(ms) },
            block: (attempt: Int) -> T,
        ): T {
            val safeRetries = maxRetries.coerceIn(0, 4)
            var attempt = 0
            while (true) {
                try {
                    return block(attempt)
                } catch (err: Throwable) {
                    if (isTlsSecurityFailure(err) ||
                        err is ExpiredTunnelHttpException ||
                        err is java.net.UnknownHostException ||
                        attempt >= safeRetries
                    ) throw err
                    val delayMs = DEFAULT_RETRY_BACKOFF_MS.getOrElse(attempt) { DEFAULT_RETRY_BACKOFF_MS.last() }
                    sleepFn(delayMs)
                    attempt++
                }
            }
        }

        fun computeServerProof(token: String, spkiPinHex: String, nonce: String, requestPath: String): String {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(token.toByteArray(Charsets.UTF_8), "HmacSHA256"))
            val msg = "chaos-vr-v1|${spkiPinHex.trim().lowercase()}|$nonce|$requestPath".toByteArray(Charsets.UTF_8)
            return mac.doFinal(msg).joinToString("") { "%02x".format(it) }
        }

        fun verifyServerProof(
            token: String,
            spkiPinHex: String,
            nonce: String,
            requestPath: String,
            receivedProofHex: String,
        ): Boolean {
            if (receivedProofHex.length != 64) return false
            val expected = computeServerProof(token, spkiPinHex, nonce, requestPath)
            return MessageDigest.isEqual(
                expected.toByteArray(Charsets.US_ASCII),
                receivedProofHex.trim().lowercase().toByteArray(Charsets.US_ASCII),
            )
        }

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
                    thumbPath = obj["thumb_path"]?.toString().orEmpty(),
                    videoCodec = obj["video_codec"]?.toString().orEmpty(),
                    rotationDeg = UniversalMediaFormatRegistry.normalizeRotationDeg(
                        (obj["rotation_deg"] as? Number)?.toInt() ?: 0,
                    ),
                    hdrFormat = obj["hdr_format"]?.toString().orEmpty(),
                    recommendedMode = obj["recommended_mode"]?.toString().orEmpty().ifEmpty { "direct" },
                    streamRemuxPath = obj["stream_remux_path"]?.toString().orEmpty()
                        .takeIf { it.isNotEmpty() && MediaPlaybackPolicy.isValidRemoteStreamPath(it) }.orEmpty(),
                    streamTranscodePath = obj["stream_transcode_path"]?.toString().orEmpty()
                        .takeIf { it.isNotEmpty() && MediaPlaybackPolicy.isValidRemoteStreamPath(it) }.orEmpty(),
                    audioTracks = parseAudioTracks(obj["audio_tracks"] as? List<Any?>),
                    subtitleTracks = parseSubtitleTracks(obj["subtitle_tracks"] as? List<Any?>),
                    chapters = parseChapters(obj["chapters"] as? List<Any?>),
                )
            }
            return out
        }

        @Suppress("UNCHECKED_CAST")
        private fun parseAudioTracks(list: List<Any?>?): List<CompanionTrackInfo> {
            if (list == null) return emptyList()
            val out = mutableListOf<CompanionTrackInfo>()
            for ((pos, raw) in list.withIndex()) {
                val obj = raw as? Map<String, Any?> ?: continue
                val idx = (obj["index"] as? Number)?.toInt() ?: pos
                out += CompanionTrackInfo(
                    index = idx.coerceAtLeast(0),
                    codec = obj["codec"]?.toString().orEmpty(),
                    channels = ((obj["channels"] as? Number)?.toInt() ?: 2).coerceAtLeast(0),
                    language = obj["language"]?.toString().orEmpty(),
                    title = obj["title"]?.toString().orEmpty(),
                    isDefault = (obj["default"] as? Boolean) ?: false,
                )
            }
            return out
        }

        @Suppress("UNCHECKED_CAST")
        private fun parseSubtitleTracks(list: List<Any?>?): List<CompanionSubtitleTrackInfo> {
            if (list == null) return emptyList()
            val out = mutableListOf<CompanionSubtitleTrackInfo>()
            for ((pos, raw) in list.withIndex()) {
                val obj = raw as? Map<String, Any?> ?: continue
                val fetchPath = obj["fetch_path"]?.toString().orEmpty()
                if (fetchPath.isNotEmpty() && !MediaPlaybackPolicy.isValidRemoteSubtitlePath(fetchPath)) continue
                val rawIdx = (obj["index"] as? Number)?.toInt()
                val isSidecar = (obj["sidecar"] as? Boolean) ?: fetchPath.contains("/sidecar-")
                out += CompanionSubtitleTrackInfo(
                    id = obj["id"]?.toString().orEmpty().ifEmpty { if (isSidecar) "sidecar-$pos" else "$pos" },
                    index = rawIdx,
                    codec = obj["codec"]?.toString().orEmpty(),
                    language = obj["language"]?.toString().orEmpty(),
                    title = obj["title"]?.toString().orEmpty(),
                    isSidecar = isSidecar,
                    fetchPath = fetchPath,
                )
            }
            return out
        }

        @Suppress("UNCHECKED_CAST")
        private fun parseChapters(list: List<Any?>?): List<CompanionChapterInfo> {
            if (list == null) return emptyList()
            val out = mutableListOf<CompanionChapterInfo>()
            for ((pos, raw) in list.withIndex()) {
                val obj = raw as? Map<String, Any?> ?: continue
                val startSec = (obj["start_s"] as? Number)?.toDouble()
                    ?: ((obj["start_ms"] as? Number)?.toDouble()?.div(1000.0))
                    ?: continue
                if (!startSec.isFinite() || startSec < 0.0) continue
                val endSec = (obj["end_s"] as? Number)?.toDouble()
                    ?: ((obj["end_ms"] as? Number)?.toDouble()?.div(1000.0))
                    ?: startSec
                out += CompanionChapterInfo(
                    id = obj["id"]?.toString().orEmpty().ifEmpty { "ch-$pos" },
                    title = obj["title"]?.toString().orEmpty().ifEmpty { "Chapter ${pos + 1}" },
                    startMs = (startSec * 1000.0).toLong().coerceAtLeast(0L),
                    endMs = (endSec.coerceAtLeast(startSec) * 1000.0).toLong().coerceAtLeast(0L),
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

    private fun expectLiteral(lit: String) {
        if (!s.startsWith(lit, i)) throw IllegalArgumentException("Invalid JSON literal")
        i += lit.length
    }

    private fun parseValue(depth: Int = 0): Any? {
        if (depth > MAX_DEPTH) throw IllegalArgumentException("JSON nesting depth exceeded")
        skipWs()
        if (i >= s.length) throw IllegalArgumentException("Unexpected end of JSON")
        return when (s[i]) {
            '{' -> parseObject(depth + 1)
            '[' -> parseArray(depth + 1)
            '"' -> parseString()
            't' -> {
                expectLiteral("true")
                true
            }
            'f' -> {
                expectLiteral("false")
                false
            }
            'n' -> {
                expectLiteral("null")
                null
            }
            else -> parseNumber()
        }
    }

    private fun parseObject(depth: Int): Map<String, Any?> {
        val map = LinkedHashMap<String, Any?>()
        i++ // '{'
        skipWs()
        if (i < s.length && s[i] == '}') {
            i++
            return map
        }
        while (i < s.length) {
            skipWs()
            if (i >= s.length || s[i] != '"') throw IllegalArgumentException("Expected JSON object key")
            val key = parseString()
            skipWs()
            if (i >= s.length || s[i] != ':') throw IllegalArgumentException("Expected ':' in JSON object")
            i++
            map[key] = parseValue(depth)
            skipWs()
            if (i < s.length && s[i] == ',') {
                i++
                continue
            }
            if (i < s.length && s[i] == '}') {
                i++
                return map
            }
            throw IllegalArgumentException("Unterminated JSON object")
        }
        throw IllegalArgumentException("Unterminated JSON object")
    }

    private fun parseArray(depth: Int): List<Any?> {
        val list = ArrayList<Any?>()
        i++ // '['
        skipWs()
        if (i < s.length && s[i] == ']') {
            i++
            return list
        }
        while (i < s.length) {
            list += parseValue(depth)
            skipWs()
            if (i < s.length && s[i] == ',') {
                i++
                continue
            }
            if (i < s.length && s[i] == ']') {
                i++
                return list
            }
            throw IllegalArgumentException("Unterminated JSON array")
        }
        throw IllegalArgumentException("Unterminated JSON array")
    }

    private fun parseString(): String {
        val sb = StringBuilder()
        i++ // '"'
        var closed = false
        while (i < s.length) {
            val c = s[i++]
            if (c == '"') {
                closed = true
                break
            }
            if (c == '\\' && i < s.length) {
                when (val esc = s[i++]) {
                    '"', '\\', '/' -> sb.append(esc)
                    'b' -> sb.append('\b')
                    'f' -> sb.append('\u000C')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    'u' -> {
                        if (i + 4 > s.length) throw IllegalArgumentException("Truncated unicode escape")
                        val hex = s.substring(i, i + 4)
                        if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                            throw IllegalArgumentException("Invalid unicode escape")
                        }
                        sb.append(hex.toInt(16).toChar())
                        i += 4
                    }
                    else -> throw IllegalArgumentException("Invalid JSON escape")
                }
            } else {
                if (c.code < 0x20) throw IllegalArgumentException("Unescaped control character in JSON string")
                sb.append(c)
            }
        }
        if (!closed) throw IllegalArgumentException("Unterminated JSON string")
        return sb.toString()
    }

    private fun parseNumber(): Number {
        val start = i
        if (i < s.length && s[i] == '-') i++
        val digitsStart = i
        if (i < s.length && s[i] == '0') {
            i++
            if (i < s.length && s[i].isDigit()) throw IllegalArgumentException("Leading zero in JSON number")
        } else {
            while (i < s.length && s[i].isDigit()) i++
        }
        if (i == digitsStart) throw IllegalArgumentException("Invalid JSON number")
        var isFloat = false
        if (i < s.length && s[i] == '.') {
            isFloat = true
            i++
            val fracStart = i
            while (i < s.length && s[i].isDigit()) i++
            if (i == fracStart) throw IllegalArgumentException("Invalid JSON fraction")
        }
        if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
            isFloat = true
            i++
            if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
            val expStart = i
            while (i < s.length && s[i].isDigit()) i++
            if (i == expStart) throw IllegalArgumentException("Invalid JSON exponent")
        }
        val tok = s.substring(start, i)
        return if (isFloat) tok.toDouble() else tok.toLong()
    }

    companion object {
        private const val MAX_DEPTH = 32

        fun parse(raw: String): Any? {
            val parser = MiniJson(raw)
            val value = parser.parseValue()
            parser.skipWs()
            if (parser.i != parser.s.length) {
                throw IllegalArgumentException("Trailing characters after JSON value")
            }
            return value
        }
    }
}
