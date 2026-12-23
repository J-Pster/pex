package ly.anoma.hex.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceAdvisorTest {

    @Test
    fun flagshipPhoneRecommendsParakeetV3WithSimdFlags() {
        val s24Plus = DeviceAdvisor.classify(
            totalRamMb = 11_204L,
            totalCores = 10,
            bigCores = 6,
            cpuFeatures = "fp asimd asimddp i8mm bf16"
        )
        assertEquals(DeviceTier.Flagship, s24Plus.tier)
        assertEquals(LocalWhisperModel.ParakeetV3, s24Plus.recommendedModel)
        assertTrue(s24Plus.hasDotProd)
        assertTrue(s24Plus.hasI8mm)
    }

    @Test
    fun compactPhoneRecommendsWhisperSmall() {
        val compact = DeviceAdvisor.classify(
            totalRamMb = 5_500L,
            totalCores = 8,
            bigCores = 2,
            cpuFeatures = "fp asimd asimddp"
        )
        assertEquals(DeviceTier.Compact, compact.tier)
        assertEquals(LocalWhisperModel.Small, compact.recommendedModel)
        assertTrue(compact.hasDotProd)
        assertFalse(compact.hasI8mm)
    }

    @Test
    fun parakeetV3LanguageSupportAndMetadata() {
        val pt = SpeechOptions(Style.Polished, DictationLanguage.Portuguese, clean = true, translate = false)
        val en = SpeechOptions(Style.Polished, DictationLanguage.English, clean = true, translate = false)
        val esTranslate = SpeechOptions(Style.Polished, DictationLanguage.Spanish, clean = true, translate = true)
        val zh = SpeechOptions(Style.Polished, DictationLanguage.Chinese, clean = true, translate = false)

        assertTrue(LocalWhisperModel.parakeetV3Supports(pt))
        assertTrue(LocalWhisperModel.parakeetV3Supports(en))
        assertFalse(LocalWhisperModel.parakeetV3Supports(esTranslate))
        assertFalse(LocalWhisperModel.parakeetV3Supports(zh))

        assertEquals(LocalWhisperModel.ParakeetV3, LocalWhisperModel.matching("parakeet_v3"))
        assertEquals(740, ModelStore.parakeetV3.megabytes)
        assertTrue(ModelStore.parakeetV3.fileName.startsWith("parakeet-tdt-0.6b-v3-"))
        assertTrue(ModelStore.parakeetV3.fileName.endsWith(".gguf"))
    }
}
