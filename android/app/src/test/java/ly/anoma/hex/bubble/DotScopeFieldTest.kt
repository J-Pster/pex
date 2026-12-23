package ly.anoma.hex.bubble

import org.junit.Assert.assertTrue
import org.junit.Test

class DotScopeFieldTest {

    @Test
    fun recordingLoudVoiceLightsDotsAndDecaysSmoothly() {
        val scope = DotScopeField(columns = 27, rows = 7)
        repeat(20) {
            scope.step(1f / 60f, rawAudioLevel = 0.85f, mode = DotScopeField.Mode.Recording)
        }
        val peak = scope.brightness.max()
        assertTrue("Expected bright dots during loud speech, got $peak", peak > 0.5f)
        assertTrue("Expected brightness clamped <= 1", peak <= 1.0f)

        // After silence, phosphor should decay smoothly below peak
        repeat(60) {
            scope.step(1f / 60f, rawAudioLevel = 0f, mode = DotScopeField.Mode.Recording)
        }
        val afterSilence = scope.brightness.max()
        assertTrue("Expected phosphor decay after silence ($afterSilence < $peak)", afterSilence < peak)
    }

    @Test
    fun processingFlowShimmerAnimatesAcrossGrid() {
        val scope = DotScopeField(columns = 19, rows = 5)
        repeat(15) {
            scope.step(1f / 60f, rawAudioLevel = 0f, mode = DotScopeField.Mode.Processing)
        }
        val snapshotA = scope.brightness.copyOf()
        repeat(15) {
            scope.step(1f / 60f, rawAudioLevel = 0f, mode = DotScopeField.Mode.Processing)
        }
        val diff = scope.brightness.indices.sumOf { kotlin.math.abs((scope.brightness[it] - snapshotA[it]).toDouble()) }
        assertTrue("Expected Flow shimmer to animate over time, diff=$diff", diff > 0.25)
    }

    @Test
    fun resetClearsGrid() {
        val scope = DotScopeField(columns = 21, rows = 5)
        scope.step(1f / 60f, rawAudioLevel = 0.9f, mode = DotScopeField.Mode.Recording)
        scope.reset()
        assertTrue("Expected all dots cleared after reset", scope.brightness.all { it == 0f })
    }
}
