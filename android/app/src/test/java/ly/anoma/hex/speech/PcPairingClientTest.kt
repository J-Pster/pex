package ly.anoma.hex.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PcPairingClientTest {
    @Test
    fun parsesValidTailscaleQrPayload() {
        val raw = "pex://pair?url=http%3A%2F%2F100.117.77.84%3A7842&token=pex_bridge_0000000000000000&host=jpster-desktop"
        val parsed = PcPairingClient.parsePairQrUri(raw)
        assertNotNull(parsed)
        assertEquals("http://100.117.77.84:7842", parsed!!.url)
        assertEquals("pex_bridge_0000000000000000", parsed.token)
        assertEquals("jpster-desktop", parsed.host)
    }

    @Test
    fun rejectsPublicHttpQrPayload() {
        val raw = "pex://pair?url=http%3A%2F%2F8.8.8.8%3A7842&token=pex_bridge_0000000000000000"
        assertNull(PcPairingClient.parsePairQrUri(raw))
    }

    @Test
    fun rejectsMissingTokenOrWrongScheme() {
        assertNull(PcPairingClient.parsePairQrUri("https://example.com/?url=http://100.117.77.84:7842&token=abc"))
        assertNull(PcPairingClient.parsePairQrUri("pex://pair?url=http%3A%2F%2F100.117.77.84%3A7842"))
    }

    @Test
    fun parsesDiscoveryPacketAndPrefersTailscaleUrl() {
        val json = """
            {"protocol":"pex-bridge-v1","host":"jpster-desktop","port":7842,"lan_ip":"192.168.1.10","preferred_url":"http://100.117.77.84:7842","version":"3.9.1"}
        """.trimIndent()
        val pc = PcPairingClient.parseDiscoveryPacket(json, "192.168.1.10")
        assertNotNull(pc)
        assertEquals("jpster-desktop", pc!!.host)
        assertEquals("http://192.168.1.10:7842", pc.lanUrl)
        assertEquals("http://100.117.77.84:7842", pc.preferredUrl)
    }

    @Test
    fun discoveryPacketUsesSenderIpInsteadOfSpoofedLanIp() {
        val json = """
            {"protocol":"pex-bridge-v1","host":"jpster-desktop","port":7842,"lan_ip":"127.0.0.1","preferred_url":"http://100.117.77.84:7842","version":"3.9.1"}
        """.trimIndent()
        val pc = PcPairingClient.parseDiscoveryPacket(json, "192.168.1.25")
        assertNotNull(pc)
        assertEquals("http://192.168.1.25:7842", pc!!.lanUrl)
    }

    @Test
    fun rejectsMalformedPercentEncodingInQrUri() {
        assertNull(PcPairingClient.parsePairQrUri("pex://pair?url=http%ZZ100.117.77.84:7842&token=pex_bridge_0000000000000000"))
        assertNull(PcPairingClient.parsePairQrUri("pex://pair?url=http%3A%2F%2F100.117.77.84%3A7842&token=%ZZ"))
    }

    @Test
    fun resolveApprovedBridgeUrlFallsBackToLanWhenPreferredUnreachableOrLoopback() {
        val unreachableTailscale = PcPairingClient.resolveApprovedBridgeUrl(
            preferredUrl = "http://100.117.77.84:7842",
            fallbackUrl = "http://192.168.1.10:7842",
            token = "tok",
            probe = { _, _ -> BridgeHealth.Failed("timeout") },
        )
        assertEquals("http://192.168.1.10:7842", unreachableTailscale)

        val reachableTailscale = PcPairingClient.resolveApprovedBridgeUrl(
            preferredUrl = "http://100.117.77.84:7842",
            fallbackUrl = "http://192.168.1.10:7842",
            token = "tok",
            probe = { _, _ -> BridgeHealth.Ok("ready") },
        )
        assertEquals("http://100.117.77.84:7842", reachableTailscale)

        val loopbackPreferred = PcPairingClient.resolveApprovedBridgeUrl(
            preferredUrl = "http://127.0.0.1:7842",
            fallbackUrl = "http://192.168.1.10:7842",
            token = "tok",
            probe = { _, _ -> BridgeHealth.Ok("ready") },
        )
        assertEquals("http://192.168.1.10:7842", loopbackPreferred)
    }
}
