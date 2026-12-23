package ly.anoma.hex.speech

import org.junit.Assert.assertEquals
import org.junit.Test

class PostProcessingTest {
    @Test
    fun normalizesBidTicketIdsAndSpacing() {
        val cfg = PostProcessingConfig()
        assertEquals(
            "Vamos revisar o BID-1278 hoje.",
            PostProcessor.apply("Vamos revisar o bid traço 1.278  hoje .", cfg)
        )
        assertEquals(
            "Olha o BID-42 e o BID-1234",
            PostProcessor.apply("Olha o bide #42 e o BID 1,234", cfg)
        )
    }

    @Test
    fun removesPortugueseAndEnglishFillersCleanly() {
        val cfg = PostProcessingConfig()
        assertEquals(
            "preciso fazer o deploy agora.",
            PostProcessor.apply("tipo, preciso fazer, né, o deploy agora.", cfg)
        )
    }

    @Test
    fun ignoresInvalidUserRegexWithoutCrashing() {
        val broken = RegexRule("r1", "Broken", "[unclosed", "X", enabled = true)
        val cfg = PostProcessingConfig(
            enabled = true,
            cleanSpacing = true,
            removeFillers = false,
            regexRules = listOf(broken),
        )
        assertEquals("hello world", PostProcessor.apply("hello   world", cfg))
    }

    @Test
    fun disabledPostProcessingReturnsInputUntouched() {
        val cfg = PostProcessingConfig(enabled = false)
        assertEquals("tipo, bid 1278  .", PostProcessor.apply("tipo, bid 1278  .", cfg))
    }
}
