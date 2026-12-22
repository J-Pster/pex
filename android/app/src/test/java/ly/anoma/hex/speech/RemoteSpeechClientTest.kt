package ly.anoma.hex.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

class RemoteSpeechClientTest {

    @Test
    fun wavEncoderProducesValidRiffHeaderAndSamples() {
        val pcm = shortArrayOf(0, 1000, -1000, Short.MAX_VALUE)
        val wav = WavEncoder.encode(pcm, count = 4, sampleRate = 16_000)

        assertEquals(WavEncoder.HEADER_BYTES + 8, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))

        val buf = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + 8, buf.getInt(4))
        assertEquals(16_000, buf.getInt(24))
        assertEquals(8, buf.getInt(40))
        assertEquals(1000.toShort(), buf.getShort(46))
        assertEquals((-1000).toShort(), buf.getShort(48))
    }

    @Test
    fun bridgeUrlValidationAllowsTailscaleLanAndHttpsOnly() {
        assertTrue(RemoteSpeechClient.isAllowedBridgeUrl("http://100.117.77.84:7842"))
        assertTrue(RemoteSpeechClient.isAllowedBridgeUrl("http://100.64.0.1:7842"))
        assertTrue(RemoteSpeechClient.isAllowedBridgeUrl("http://100.127.255.254:7842"))
        assertTrue(RemoteSpeechClient.isAllowedBridgeUrl("http://10.0.2.2:7842"))
        assertTrue(RemoteSpeechClient.isAllowedBridgeUrl("http://192.168.1.50:7842"))
        assertTrue(RemoteSpeechClient.isAllowedBridgeUrl("http://172.16.0.5:7842"))
        assertTrue(RemoteSpeechClient.isAllowedBridgeUrl("http://jpster-desktop.tailnet.ts.net:7842"))
        assertTrue(RemoteSpeechClient.isAllowedBridgeUrl("https://hex.example.com"))

        // Public cleartext HTTP must be rejected
        assertFalse(RemoteSpeechClient.isAllowedBridgeUrl("http://example.com:7842"))
        assertFalse(RemoteSpeechClient.isAllowedBridgeUrl("http://8.8.8.8:7842"))
        assertFalse(RemoteSpeechClient.isAllowedBridgeUrl("http://100.63.255.255:7842"))
        assertFalse(RemoteSpeechClient.isAllowedBridgeUrl("http://100.128.0.1:7842"))
        assertFalse(RemoteSpeechClient.isAllowedBridgeUrl("ftp://100.117.77.84:7842"))
        assertFalse(RemoteSpeechClient.isAllowedBridgeUrl(""))

        // Out-of-range ports must be rejected; boundary ports 1 and 65535 allowed
        assertFalse(RemoteSpeechClient.isAllowedBridgeUrl("http://100.64.0.1:99999"))
        assertFalse(RemoteSpeechClient.isAllowedBridgeUrl("http://100.64.0.1:0"))
        assertFalse(RemoteSpeechClient.isAllowedBridgeUrl("https://hex.example.com:70000"))
        assertTrue(RemoteSpeechClient.isAllowedBridgeUrl("http://100.64.0.1:1"))
        assertTrue(RemoteSpeechClient.isAllowedBridgeUrl("http://100.64.0.1:65535"))
    }

    @Test
    fun sanitizeHeaderTokenStripsCrLfAndWhitespace() {
        assertEquals("abc123", RemoteSpeechClient.sanitizeHeaderToken("  abc\r\n123\n "))
        assertEquals("", RemoteSpeechClient.sanitizeHeaderToken("\r\n  \n"))
    }

    @Test
    fun checkBridgeHealthAndTranscribeDoNotFollowRedirects() {
        ServerSocket(0).use { server ->
            val port = server.localPort
            val worker = thread(isDaemon = true) {
                repeat(2) {
                    server.accept().use { sock ->
                        val input = sock.getInputStream().bufferedReader()
                        // Drain request headers
                        var line = input.readLine()
                        while (!line.isNullOrEmpty()) {
                            line = input.readLine()
                        }
                        val response = "HTTP/1.1 302 Found\r\nLocation: http://example.com/evil\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        sock.getOutputStream().write(response.toByteArray(Charsets.US_ASCII))
                        sock.getOutputStream().flush()
                    }
                }
            }
            val baseUrl = "http://127.0.0.1:$port"
            val health = RemoteSpeechClient.checkBridgeHealth(baseUrl, "tok\r\nen")
            assertEquals(BridgeHealth.Failed("HTTP 302"), health)

            val seen = mutableListOf<HttpURLConnection?>()
            val wav = WavEncoder.encode(shortArrayOf(0, 1), count = 2)
            val result = RemoteSpeechClient.transcribeHexBridge(wav, baseUrl, "tok\nen", "en") { seen.add(it) }
            assertEquals(RemoteResult.Error("Bridge HTTP 302"), result)
            assertEquals(2, seen.size)
            assertTrue(seen[0] != null)
            assertTrue(seen[1] == null)
            worker.join(2000)
        }
    }

    @Test
    fun remoteFallbackMatchingDefaultsToLocal() {
        assertEquals(RemoteFallback.Local, RemoteFallback.matching(null))
        assertEquals(RemoteFallback.Local, RemoteFallback.matching("unknown"))
        assertEquals(RemoteFallback.Local, RemoteFallback.matching("local"))
        assertEquals(RemoteFallback.ElevenLabs, RemoteFallback.matching("elevenlabs"))
    }
}
