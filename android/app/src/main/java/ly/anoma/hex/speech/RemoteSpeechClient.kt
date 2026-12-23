package ly.anoma.hex.speech

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

/** 1-level fallback when the desktop Tailscale Hex server is unreachable. */
internal enum class RemoteFallback(val id: String) {
    Local("local"),
    ElevenLabs("elevenlabs");

    companion object {
        fun matching(id: String?): RemoteFallback = entries.firstOrNull { it.id == id } ?: Local
    }
}

internal sealed interface RemoteResult {
    data class Text(val text: String) : RemoteResult
    data class Error(val message: String) : RemoteResult
}

internal sealed interface BridgeHealth {
    data class Ok(val detail: String) : BridgeHealth
    data class Failed(val reason: String) : BridgeHealth
}

internal sealed interface DesktopHistoryResult {
    data class Ok(val host: String, val items: List<DictationHistoryItem>) : DesktopHistoryResult
    data class Failed(val reason: String) : DesktopHistoryResult
}

internal data class DesktopReplacement(val heard: String, val write: String)

internal sealed interface DesktopPostProcessingResult {
    data class Ok(
        val cleanUpWhatISay: Boolean,
        val vocabulary: List<String>,
        val replacements: List<DesktopReplacement>,
    ) : DesktopPostProcessingResult

    data class Failed(val reason: String) : DesktopPostProcessingResult
}

/** HTTP client for desktop Hex Tailscale bridge and optional ElevenLabs Scribe v2 fallback.
 * Uses only Android's built-in HttpURLConnection (zero extra dependencies). */
internal object RemoteSpeechClient {
    private const val BRIDGE_CONNECT_TIMEOUT_MS = 2_500
    private const val BRIDGE_READ_TIMEOUT_MS = 30_000
    private const val ELEVENLABS_CONNECT_TIMEOUT_MS = 8_000
    private const val ELEVENLABS_READ_TIMEOUT_MS = 30_000
    private const val ELEVENLABS_URL = "https://api.elevenlabs.io/v1/speech-to-text"

    /** Validates a bridge URL: HTTPS is always allowed; cleartext HTTP is allowed ONLY for
     * Tailscale CGNAT (100.64.0.0/10), RFC 1918 private LANs, and loopback/emulator host. */
    internal fun isAllowedBridgeUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return false
        val uri = try { URI(trimmed) } catch (_: Exception) { return false }
        if (uri.port != -1 && uri.port !in 1..65535) return false
        val scheme = uri.scheme?.lowercase() ?: return false
        val host = uri.host?.lowercase() ?: return false
        if (scheme == "https") return true
        if (scheme != "http") return false
        return isPrivateOrTailscaleHost(host)
    }

    internal fun sanitizeHeaderToken(token: String): String =
        token.replace("\r", "").replace("\n", "").trim()

    internal fun isPrivateOrTailscaleHost(host: String): Boolean {
        if (host == "localhost" || host == "127.0.0.1" || host == "::1") return true
        if (host.endsWith(".ts.net") || host.endsWith(".local")) return true
        val parts = host.split('.')
        if (parts.size != 4) return false
        val octets = parts.map { it.toIntOrNull() ?: return false }
        if (octets.any { it !in 0..255 }) return false
        val (a, b) = octets[0] to octets[1]
        return when {
            a == 10 -> true // RFC 1918 10.0.0.0/8 (includes Android emulator host 10.0.2.2)
            a == 127 -> true // Loopback
            a == 192 && b == 168 -> true // RFC 1918 192.168.0.0/16
            a == 172 && b in 16..31 -> true // RFC 1918 172.16.0.0/12
            a == 100 && b in 64..127 -> true // Tailscale CGNAT 100.64.0.0/10
            else -> false
        }
    }

    fun checkBridgeHealth(baseUrl: String, token: String): BridgeHealth {
        val clean = baseUrl.trim().trimEnd('/')
        if (!isAllowedBridgeUrl(clean)) {
            return BridgeHealth.Failed("Invalid URL (use Tailscale/LAN http:// or https://)")
        }
        var conn: HttpURLConnection? = null
        return try {
            val c = (URL("$clean/health").openConnection() as HttpURLConnection)
            conn = c
            c.instanceFollowRedirects = false
            c.requestMethod = "GET"
            c.connectTimeout = BRIDGE_CONNECT_TIMEOUT_MS
            c.readTimeout = 4_000
            val cleanToken = sanitizeHeaderToken(token)
            if (cleanToken.isNotEmpty()) c.setRequestProperty("Authorization", "Bearer $cleanToken")
            val code = c.responseCode
            val body = readResponseBody(c)
            if (code in 200..299) {
                val json = runCatching { JSONObject(body) }.getOrNull()
                val hexObj = json?.optJSONObject("hex")
                val modelName = hexObj?.optJSONObject("model")?.optString("name")?.takeIf { it.isNotBlank() }
                BridgeHealth.Ok(modelName ?: "Desktop Hex ready")
            } else if (code == 401) {
                BridgeHealth.Failed("Unauthorized — check auth token")
            } else {
                BridgeHealth.Failed("HTTP $code")
            }
        } catch (e: Exception) {
            BridgeHealth.Failed(e.message ?: "Connection failed")
        } finally {
            conn?.disconnect()
        }
    }

    fun transcribeHexBridge(
        wav: ByteArray,
        baseUrl: String,
        token: String,
        language: String?,
        onConnection: ((HttpURLConnection?) -> Unit)? = null,
    ): RemoteResult {
        val clean = baseUrl.trim().trimEnd('/')
        if (!isAllowedBridgeUrl(clean)) return RemoteResult.Error("Invalid bridge URL")
        val query = if (!language.isNullOrBlank()) "?language=${URLEncoder.encode(language, "UTF-8")}" else ""
        var conn: HttpURLConnection? = null
        return try {
            val c = (URL("$clean/transcriptions$query").openConnection() as HttpURLConnection)
            conn = c
            onConnection?.invoke(c)
            c.instanceFollowRedirects = false
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = BRIDGE_CONNECT_TIMEOUT_MS
            c.readTimeout = BRIDGE_READ_TIMEOUT_MS
            c.setFixedLengthStreamingMode(wav.size)
            c.setRequestProperty("Content-Type", "audio/wav")
            val cleanToken = sanitizeHeaderToken(token)
            if (cleanToken.isNotEmpty()) c.setRequestProperty("Authorization", "Bearer $cleanToken")
            c.outputStream.use { it.write(wav) }

            val code = c.responseCode
            val body = readResponseBody(c)
            if (code !in 200..299) return RemoteResult.Error("Bridge HTTP $code")
            val json = JSONObject(body)
            val text = json.optString("transcript").ifBlank { json.optString("text") }.trim()
            RemoteResult.Text(text)
        } catch (e: Exception) {
            RemoteResult.Error(e.message ?: "Bridge unreachable")
        } finally {
            onConnection?.invoke(null)
            conn?.disconnect()
        }
    }

    fun transcribeElevenLabs(
        wav: ByteArray,
        apiKey: String,
        language: String?,
        keyterms: List<String> = emptyList(),
        onConnection: ((HttpURLConnection?) -> Unit)? = null,
    ): RemoteResult {
        val cleanKey = sanitizeHeaderToken(apiKey)
        if (cleanKey.isEmpty()) return RemoteResult.Error("Missing ElevenLabs API key")
        val boundary = "----HexBoundary${UUID.randomUUID().toString().replace("-", "")}"
        val payload = buildElevenLabsMultipart(boundary, wav, language, keyterms)
        var conn: HttpURLConnection? = null
        return try {
            val c = (URL(ELEVENLABS_URL).openConnection() as HttpURLConnection)
            conn = c
            onConnection?.invoke(c)
            c.instanceFollowRedirects = false
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = ELEVENLABS_CONNECT_TIMEOUT_MS
            c.readTimeout = ELEVENLABS_READ_TIMEOUT_MS
            c.setFixedLengthStreamingMode(payload.size)
            c.setRequestProperty("xi-api-key", cleanKey)
            c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            c.outputStream.use { it.write(payload) }

            val code = c.responseCode
            val body = readResponseBody(c)
            if (code !in 200..299) return RemoteResult.Error("ElevenLabs HTTP $code")
            val json = JSONObject(body)
            RemoteResult.Text(json.optString("text").trim())
        } catch (e: Exception) {
            RemoteResult.Error(e.message ?: "ElevenLabs error")
        } finally {
            onConnection?.invoke(null)
            conn?.disconnect()
        }
    }

    private fun buildElevenLabsMultipart(boundary: String, wav: ByteArray, language: String?, keyterms: List<String>): ByteArray {
        val out = ByteArrayOutputStream(wav.size + 512)
        fun field(name: String, value: String) {
            out.write("--$boundary\r\n".toByteArray(Charsets.UTF_8))
            out.write("Content-Disposition: form-data; name=\"$name\"\r\n\r\n".toByteArray(Charsets.UTF_8))
            out.write("$value\r\n".toByteArray(Charsets.UTF_8))
        }
        field("model_id", "scribe_v2")
        if (!language.isNullOrBlank()) field("language_code", language)
        val limited = keyterms.map { it.take(50) }.filter { it.isNotBlank() }.take(1000)
        if (limited.isNotEmpty()) field("keyterms", JSONArray(limited).toString())

        out.write("--$boundary\r\n".toByteArray(Charsets.UTF_8))
        out.write("Content-Disposition: form-data; name=\"file\"; filename=\"dictation.wav\"\r\n".toByteArray(Charsets.UTF_8))
        out.write("Content-Type: audio/wav\r\n\r\n".toByteArray(Charsets.UTF_8))
        out.write(wav)
        out.write("\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8))
        return out.toByteArray()
    }

    fun fetchDesktopHistory(baseUrl: String, token: String, limit: Int = 100): DesktopHistoryResult {
        val clean = baseUrl.trim().trimEnd('/')
        if (!isAllowedBridgeUrl(clean)) {
            return DesktopHistoryResult.Failed("Invalid server URL")
        }
        val cleanToken = sanitizeHeaderToken(token)
        var conn: HttpURLConnection? = null
        return try {
            val clamped = limit.coerceIn(1, 200)
            conn = (URL("$clean/history?limit=$clamped").openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "GET"
                connectTimeout = BRIDGE_CONNECT_TIMEOUT_MS
                readTimeout = 8_000
                if (cleanToken.isNotEmpty()) setRequestProperty("Authorization", "Bearer $cleanToken")
            }
            val code = conn.responseCode
            val body = readResponseBody(conn)
            if (code !in 200..299) {
                return DesktopHistoryResult.Failed(if (code == 401) "Auth token rejected" else "HTTP $code")
            }
            val json = JSONObject(body)
            val host = json.optString("host").trim().ifEmpty { "PC" }
            val arr = json.optJSONArray("items") ?: JSONArray()
            val items = buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val text = obj.optString("text").trim()
                    if (text.isEmpty()) continue
                    val app = obj.optString("app").trim().takeIf { it.isNotEmpty() }
                    val model = obj.optString("model").trim().takeIf { it.isNotEmpty() }
                    val detail = listOfNotNull(app, model).joinToString(" · ").takeIf { it.isNotEmpty() }
                    add(
                        DictationHistoryItem(
                            id = obj.optString("id").ifBlank { "pc-$i" },
                            text = text,
                            timestampMs = obj.optLong("timestamp_ms", 0L),
                            source = HistorySource.DesktopPc,
                            detail = detail,
                        )
                    )
                }
            }
            DesktopHistoryResult.Ok(host = host, items = items)
        } catch (e: Exception) {
            DesktopHistoryResult.Failed(e.message ?: "PC unreachable")
        } finally {
            conn?.disconnect()
        }
    }

    fun fetchDesktopPostProcessing(baseUrl: String, token: String): DesktopPostProcessingResult {
        val clean = baseUrl.trim().trimEnd('/')
        if (!isAllowedBridgeUrl(clean)) {
            return DesktopPostProcessingResult.Failed("Invalid server URL")
        }
        val cleanToken = sanitizeHeaderToken(token)
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL("$clean/config/post-processing").openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "GET"
                connectTimeout = BRIDGE_CONNECT_TIMEOUT_MS
                readTimeout = 8_000
                if (cleanToken.isNotEmpty()) setRequestProperty("Authorization", "Bearer $cleanToken")
            }
            val code = conn.responseCode
            val body = readResponseBody(conn)
            if (code !in 200..299) {
                return DesktopPostProcessingResult.Failed(if (code == 401) "Auth token rejected" else "HTTP $code")
            }
            val json = JSONObject(body)
            val cleanUp = json.optBoolean("clean_up_what_i_say", true)
            val vocabArr = json.optJSONArray("vocabulary") ?: JSONArray()
            val vocab = buildList(vocabArr.length()) {
                for (i in 0 until vocabArr.length()) {
                    val t = vocabArr.optString(i).trim()
                    if (t.isNotEmpty()) add(t)
                }
            }
            val repArr = json.optJSONArray("replacements") ?: JSONArray()
            val reps = buildList(repArr.length()) {
                for (i in 0 until repArr.length()) {
                    val obj = repArr.optJSONObject(i) ?: continue
                    val heard = obj.optString("heard").trim()
                    val write = obj.optString("write").trim()
                    if (heard.isNotEmpty() && write.isNotEmpty()) add(DesktopReplacement(heard, write))
                }
            }
            DesktopPostProcessingResult.Ok(cleanUpWhatISay = cleanUp, vocabulary = vocab, replacements = reps)
        } catch (e: Exception) {
            DesktopPostProcessingResult.Failed(e.message ?: "PC unreachable")
        } finally {
            conn?.disconnect()
        }
    }

    private fun readResponseBody(conn: HttpURLConnection): String {
        val stream = try {
            if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
        } catch (_: IOException) {
            conn.errorStream
        } ?: return ""
        return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }
}
