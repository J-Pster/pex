package ly.anoma.hex.speech

import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder

internal data class DiscoveredPc(
    val host: String,
    val lanUrl: String,
    val preferredUrl: String,
    val version: String,
)

internal data class PairQrPayload(
    val url: String,
    val token: String,
    val host: String?,
)

internal sealed interface PairStartResult {
    data class Waiting(
        val requestId: String,
        val code: String,
        val host: String,
        val targetUrl: String,
    ) : PairStartResult

    data class Failed(val reason: String) : PairStartResult
}

internal sealed interface PairPollResult {
    data object Pending : PairPollResult
    data class Approved(
        val url: String,
        val token: String,
        val host: String,
        val lanUrl: String? = null,
    ) : PairPollResult
    data object Denied : PairPollResult
    data object Expired : PairPollResult
    data class Failed(val reason: String) : PairPollResult
}

/** LAN UDP discovery + Desktop-approved pairing + QR URI parser for PEX Desktop Mobile Bridge. */
internal object PcPairingClient {
    const val DISCOVERY_PORT = 7843
    private val DISCOVERY_MAGIC = "PEX_DISCOVER_V1".toByteArray(Charsets.UTF_8)
    private const val PAIR_CONNECT_TIMEOUT_MS = 3_000
    private const val PAIR_READ_TIMEOUT_MS = 5_000

    /** Parses a `pex://pair?url=...&token=...&host=...` QR payload and validates the target URL. */
    fun parsePairQrUri(raw: String): PairQrPayload? = try {
        val trimmed = raw.trim()
        val uri = URI(trimmed)
        if (!uri.scheme.equals("pex", ignoreCase = true) || !uri.host.equals("pair", ignoreCase = true)) {
            null
        } else {
            val query = uri.rawQuery
            if (query == null) {
                null
            } else {
                val params = mutableMapOf<String, String>()
                for (part in query.split('&')) {
                    if (part.isEmpty()) continue
                    val idx = part.indexOf('=')
                    if (idx <= 0) continue
                    val k = URLDecoder.decode(part.substring(0, idx), "UTF-8")
                    val v = URLDecoder.decode(part.substring(idx + 1), "UTF-8").trim()
                    if (v.isNotEmpty()) params[k] = v
                }
                val url = params["url"]?.trimEnd('/')
                val rawToken = params["token"]
                if (url == null || rawToken == null) {
                    null
                } else {
                    val token = RemoteSpeechClient.sanitizeHeaderToken(rawToken)
                    if (token.isEmpty() || !RemoteSpeechClient.isAllowedBridgeUrl(url)) {
                        null
                    } else {
                        val host = params["host"]?.takeIf { it.isNotBlank() }
                        PairQrPayload(url = url, token = token, host = host)
                    }
                }
            }
        }
    } catch (_: Exception) {
        null
    }

    internal fun isLoopbackUrl(rawUrl: String): Boolean {
        val uri = try { URI(rawUrl.trim()) } catch (_: Exception) { return false }
        val host = uri.host?.lowercase() ?: return false
        if (host == "localhost" || host == "::1") return true
        val parts = host.split('.')
        return parts.size == 4 && parts[0] == "127" && parts.all { it.toIntOrNull() in 0..255 }
    }

    /** Picks `preferredUrl` when it is non-loopback and reachable from this phone; otherwise falls back to `fallbackUrl`. */
    internal fun resolveApprovedBridgeUrl(
        preferredUrl: String,
        fallbackUrl: String,
        token: String,
        probe: (String, String) -> BridgeHealth = RemoteSpeechClient::checkBridgeHealth,
    ): String {
        val preferred = preferredUrl.trim().trimEnd('/')
        val fallback = fallbackUrl.trim().trimEnd('/')
        val fallbackUsable = fallback.isNotEmpty() && RemoteSpeechClient.isAllowedBridgeUrl(fallback)
        if (preferred.isEmpty() || !RemoteSpeechClient.isAllowedBridgeUrl(preferred)) {
            return if (fallbackUsable) fallback else preferred
        }
        if (fallbackUsable && isLoopbackUrl(preferred) && !isLoopbackUrl(fallback)) {
            return fallback
        }
        if (!fallbackUsable || preferred == fallback) {
            return preferred
        }
        return if (probe(preferred, token) is BridgeHealth.Ok) preferred else fallback
    }

    internal fun parseDiscoveryPacket(jsonText: String, senderIp: String): DiscoveredPc? {
        val protocol = extractJsonString(jsonText, "protocol") ?: return null
        if (protocol != "pex-bridge-v1") return null
        val port = extractJsonInt(jsonText, "port") ?: 7842
        if (port !in 1..65535) return null
        val cleanSenderIp = senderIp.trim()
        if (cleanSenderIp.isEmpty()) return null
        val host = extractJsonString(jsonText, "host")?.trim().orEmpty().ifEmpty { cleanSenderIp }
        val lanUrl = "http://$cleanSenderIp:$port"
        if (!RemoteSpeechClient.isAllowedBridgeUrl(lanUrl)) return null
        val rawPreferred = extractJsonString(jsonText, "preferred_url")?.trim()?.trimEnd('/').orEmpty()
        val preferredUrl = if (rawPreferred.isNotEmpty() && RemoteSpeechClient.isAllowedBridgeUrl(rawPreferred)) {
            rawPreferred
        } else {
            lanUrl
        }
        val version = extractJsonString(jsonText, "version")?.trim().orEmpty()
        return DiscoveredPc(
            host = host,
            lanUrl = lanUrl,
            preferredUrl = preferredUrl,
            version = version,
        )
    }

    private fun extractJsonString(json: String, key: String): String? {
        val regex = Regex("\"${Regex.escape(key)}\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
        val raw = regex.find(json)?.groupValues?.get(1) ?: return null
        return raw.replace("\\\"", "\"").replace("\\\\", "\\").replace("\\/", "/")
    }

    private fun extractJsonInt(json: String, key: String): Int? {
        val regex = Regex("\"${Regex.escape(key)}\"\\s*:\\s*(\\d+)")
        return regex.find(json)?.groupValues?.get(1)?.toIntOrNull()
    }

    /** Broadcasts `PEX_DISCOVER_V1` on the local Wi-Fi/LAN and collects responding PEX Desktop hosts. */
    fun discoverPcs(timeoutMs: Int = 1_500): List<DiscoveredPc> {
        val found = linkedMapOf<String, DiscoveredPc>()
        val targets = linkedSetOf<InetAddress>()
        try {
            targets.add(InetAddress.getByName("255.255.255.255"))
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces != null && ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                for (addr in iface.interfaceAddresses) {
                    val broadcast = addr.broadcast
                    if (broadcast is Inet4Address) targets.add(broadcast)
                }
            }
        } catch (_: Exception) {
            // Best-effort interface enumeration; 255.255.255.255 still attempted.
        }

        val socket = try {
            DatagramSocket().apply {
                broadcast = true
                soTimeout = 300
            }
        } catch (_: Exception) {
            return emptyList()
        }

        socket.use { sock ->
            for (target in targets) {
                try {
                    val packet = DatagramPacket(DISCOVERY_MAGIC, DISCOVERY_MAGIC.size, target, DISCOVERY_PORT)
                    sock.send(packet)
                } catch (_: Exception) {
                    // Ignore unreachable interfaces.
                }
            }

            val deadline = System.currentTimeMillis() + timeoutMs
            val buf = ByteArray(1024)
            while (System.currentTimeMillis() < deadline) {
                val remaining = (deadline - System.currentTimeMillis()).toInt().coerceAtLeast(1)
                sock.soTimeout = remaining.coerceAtMost(300)
                try {
                    val resp = DatagramPacket(buf, buf.size)
                    sock.receive(resp)
                    val senderIp = resp.address?.hostAddress ?: continue
                    val text = String(resp.data, resp.offset, resp.length, Charsets.UTF_8)
                    val pc = parseDiscoveryPacket(text, senderIp) ?: continue
                    found[pc.lanUrl] = pc
                } catch (_: SocketTimeoutException) {
                    // Continue until deadline.
                } catch (_: Exception) {
                    break
                }
            }
        }
        return found.values.toList()
    }

    /** Sends an unauthenticated pairing request to a discovered PC; Desktop prompts the user to approve. */
    fun requestPairing(baseUrl: String, deviceName: String): PairStartResult {
        val clean = baseUrl.trim().trimEnd('/')
        if (!RemoteSpeechClient.isAllowedBridgeUrl(clean)) {
            return PairStartResult.Failed("Invalid PC address")
        }
        var conn: HttpURLConnection? = null
        return try {
            val payload = JSONObject().put("device_name", deviceName.take(64)).toString().toByteArray(Charsets.UTF_8)
            conn = (URL("$clean/pair/request").openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "POST"
                connectTimeout = PAIR_CONNECT_TIMEOUT_MS
                readTimeout = PAIR_READ_TIMEOUT_MS
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setFixedLengthStreamingMode(payload.size)
            }
            conn.outputStream.use { it.write(payload) }
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                return PairStartResult.Failed("PC returned HTTP $status")
            }
            val json = JSONObject(body)
            val requestId = json.optString("request_id").trim()
            val code = json.optString("code").trim()
            val host = json.optString("host").trim().ifEmpty { clean }
            if (requestId.isEmpty() || code.isEmpty()) {
                PairStartResult.Failed("Invalid pairing response from PC")
            } else {
                PairStartResult.Waiting(requestId = requestId, code = code, host = host, targetUrl = clean)
            }
        } catch (e: Exception) {
            PairStartResult.Failed(e.message ?: "Could not reach PC")
        } finally {
            conn?.disconnect()
        }
    }

    /** Polls the Desktop pairing status until approved, denied, or expired. */
    fun pollPairingStatus(baseUrl: String, requestId: String): PairPollResult {
        val clean = baseUrl.trim().trimEnd('/')
        if (!RemoteSpeechClient.isAllowedBridgeUrl(clean)) {
            return PairPollResult.Failed("Invalid PC address")
        }
        var conn: HttpURLConnection? = null
        return try {
            val encodedId = URLEncoder.encode(requestId, "UTF-8")
            conn = (URL("$clean/pair/status?id=$encodedId").openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "GET"
                connectTimeout = PAIR_CONNECT_TIMEOUT_MS
                readTimeout = PAIR_READ_TIMEOUT_MS
            }
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                return PairPollResult.Failed("HTTP $status")
            }
            val json = JSONObject(body)
            when (json.optString("status")) {
                "pending" -> PairPollResult.Pending
                "denied" -> PairPollResult.Denied
                "expired" -> PairPollResult.Expired
                "approved" -> {
                    val url = json.optString("url").trim().trimEnd('/')
                    val lanUrl = json.optString("lan_url").trim().trimEnd('/').takeIf {
                        it.isNotEmpty() && RemoteSpeechClient.isAllowedBridgeUrl(it)
                    }
                    val token = RemoteSpeechClient.sanitizeHeaderToken(json.optString("token"))
                    val host = json.optString("host").trim()
                    val effectiveUrl = if (RemoteSpeechClient.isAllowedBridgeUrl(url)) url else lanUrl.orEmpty()
                    if (token.isEmpty() || effectiveUrl.isEmpty()) {
                        PairPollResult.Failed("Invalid credentials from PC")
                    } else {
                        PairPollResult.Approved(url = effectiveUrl, token = token, host = host, lanUrl = lanUrl)
                    }
                }
                else -> PairPollResult.Failed("Unexpected status")
            }
        } catch (e: Exception) {
            PairPollResult.Failed(e.message ?: "Connection lost")
        } finally {
            conn?.disconnect()
        }
    }
}
