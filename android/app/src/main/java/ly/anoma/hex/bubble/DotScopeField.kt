package ly.anoma.hex.bubble

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Kotlin port of Hex Desktop's Dot Scope simulation (`src/rune_hud/dot_scope/scope.rs`).
 *
 * Steps a braided pair of voice-reactive oscilloscope traces with spring-damped amplitude,
 * center-out history propagation, phosphor decay, and a left-to-right Flow shimmer while
 * transcribing. Designed for zero heap allocations per frame.
 */
internal class DotScopeField(
    val columns: Int = 27,
    val rows: Int = 7
) {
    enum class Mode { Recording, Processing }

    companion object {
        private const val TAU = (2.0 * PI).toFloat()
        private const val FIXED_DT = 1f / 120f
        private const val HISTORY = 256
        private val SPEEDS = floatArrayOf(0.8f, 1.25f, 1.85f, 2.6f)
        private val BASE = floatArrayOf(0.55f, 0.42f, 0.30f, 0.20f)
        private val SPATIAL = floatArrayOf(1.4f, 2.4f, 3.8f, 5.6f)
        private const val HELIX_CYCLES = 1.6f
        private const val RESPONSE_HZ = 6.5f
        private const val RELEASE_S = 0.15f
        private const val PHOSPHOR_S = 0.42f
        private const val HISTORY_SPEED = 110f
        private const val FLOW_SPACING = 0.70f
        private const val SHIMMER_PASS_S = 0.55f
    }

    /** Normalized 0..1 brightness for each dot, row-major [row * columns + col]. */
    val brightness = FloatArray(columns * rows)

    /** Normalized 0..1 freshness (1 = newly lit core, 0 = decayed phosphor tail). */
    val freshness = FloatArray(columns * rows)

    // Voice envelope state
    private var voiceLevel = 0f
    private var voiceBand = 0f

    // Trace A & B state
    private var envelope = 0f
    private var amplitude = 0f
    private var amplitudeVel = 0f
    private val phasesA = floatArrayOf(0.0f, 1.1f, 2.3f, 3.7f)
    private val phasesB = floatArrayOf(PI.toFloat(), 4.2f, 0.6f, 5.1f)
    private var carrierPhase = 0f
    private var flowTime = 0f
    private var accumulator = 0f

    // Ring buffer of past amplitudes for center-out ripple propagation
    private val history = FloatArray(HISTORY)
    private var historyHead = 0

    fun reset() {
        brightness.fill(0f)
        freshness.fill(0f)
        voiceLevel = 0f
        voiceBand = 0f
        envelope = 0f
        amplitude = 0f
        amplitudeVel = 0f
        carrierPhase = 0f
        flowTime = 0f
        accumulator = 0f
        history.fill(0f)
        historyHead = 0
    }

    /** Advance simulation by [dtSeconds] (clamped to avoid jumps after pauses). */
    fun step(dtSeconds: Float, rawAudioLevel: Float, mode: Mode) {
        val clampedDt = dtSeconds.coerceIn(0f, 0.05f)
        accumulator += clampedDt
        var steps = 0
        while (accumulator >= FIXED_DT && steps < 8) {
            tickFixed(FIXED_DT, rawAudioLevel, mode)
            accumulator -= FIXED_DT
            steps++
        }
        renderGrid(mode)
    }

    private fun tickFixed(h: Float, rawLevel: Float, mode: Mode) {
        val shaped = if (mode == Mode.Recording) {
            (sqrt(rawLevel.coerceIn(0f, 1f)) * 1.45f).coerceIn(0.06f, 1f)
        } else {
            0.18f
        }

        // Smooth voice level (fast attack, smooth release)
        val levelTau = if (shaped > voiceLevel) 0.035f else 0.095f
        voiceLevel += (shaped - voiceLevel) * (1f - exp(-h / levelTau))
        val bandTau = if (shaped > voiceBand) 0.025f else 0.14f
        voiceBand += (shaped - voiceBand) * (1f - exp(-h / bandTau))

        // Spring-damped trace amplitude (matches Desktop Dot Scope response = 6.5 Hz, z = 0.52)
        val envTau = if (voiceLevel > envelope) 0.022f else RELEASE_S
        envelope += (voiceLevel - envelope) * (1f - exp(-h / envTau))
        val w = TAU * RESPONSE_HZ
        val z = 0.52f
        amplitudeVel += (-w * w * (amplitude - envelope) - 2f * z * w * amplitudeVel) * h
        amplitude += amplitudeVel * h

        // Advance dual-helix braid phases
        val go = 0.6f + 1.1f * min(envelope * 1.6f, 1f)
        for (i in 0 until 4) {
            val delta = h * TAU * SPEEDS[i] * go
            phasesA[i] = (phasesA[i] + delta) % TAU
            phasesB[i] = (phasesB[i] + delta * 0.94f) % TAU
        }
        carrierPhase = (carrierPhase + h * TAU * (0.28f + 0.55f * go)) % TAU
        if (mode == Mode.Processing) {
            flowTime += h
        }

        // Push current amplitude into center-out history ring buffer
        history[historyHead] = max(amplitude, 0f)
        historyHead = (historyHead + 1) % HISTORY

        // Phosphor persistence decay across all dots
        val decay = exp(-h / PHOSPHOR_S)
        val freshDecay = exp(-h / 0.15f)
        for (i in brightness.indices) {
            brightness[i] *= decay
            freshness[i] *= freshDecay
        }
    }

    private fun pastAmplitude(delaySec: Float): Float {
        val d = (delaySec / FIXED_DT).coerceIn(0f, (HISTORY - 2).toFloat())
        val idx = floor(d).toInt()
        val frac = d - idx
        val a = (historyHead + 2 * HISTORY - 1 - idx) % HISTORY
        val b = (a + HISTORY - 1) % HISTORY
        return history[a] * (1f - frac) + history[b] * frac
    }

    private fun renderGrid(mode: Mode) {
        val halfCol = (columns - 1) / 2f
        val halfRow = (rows - 1) / 2f
        val emphasis = 0.35f + 0.65f * min(voiceBand / (voiceBand + 0.06f), 2f)

        // Left-to-right shimmer band offset during Processing (Flow mode)
        val flowOffset = (flowTime / SHIMMER_PASS_S) * FLOW_SPACING

        for (c in 0 until columns) {
            // u in [-1, 1] across plate
            val u = if (halfCol > 0f) (c - halfCol) / halfCol else 0f
            val edgeFade = smoothstep(1.05f, 0.55f, abs(u))
            val delay = (abs(u) * 56f) / HISTORY_SPEED
            val amp = if (mode == Mode.Recording) {
                pastAmplitude(delay)
            } else {
                0.24f
            }

            // Dual braided oscilloscope traces (Trace A and Trace B)
            var sumA = 0f
            var sumB = 0f
            for (k in 0 until 4) {
                val x = u * SPATIAL[k]
                sumA += BASE[k] * sin(x + phasesA[k])
                sumB += BASE[k] * sin(x - phasesB[k])
            }
            val helix = sin(u * PI.toFloat() * HELIX_CYCLES + carrierPhase)
            val traceA = (0.12f * helix + amp * emphasis * sumA * 0.72f) * edgeFade
            val traceB = (-0.12f * helix + amp * emphasis * sumB * 0.72f) * edgeFade

            // Flow shimmer light in Processing mode
            val shimmerBoost = if (mode == Mode.Processing) {
                val xNorm = (u + 1f) * 0.5f // 0..1 left to right
                val dist = (((xNorm - flowOffset) % FLOW_SPACING) + FLOW_SPACING) % FLOW_SPACING - FLOW_SPACING * 0.5f
                val band = exp(-(dist / 0.16f) * (dist / 0.16f))
                0.25f + 0.75f * band
            } else {
                1f
            }

            for (r in 0 until rows) {
                val y = if (halfRow > 0f) (r - halfRow) / halfRow else 0f
                val dA = abs(y - traceA)
                val dB = abs(y - traceB)
                val hitA = exp(-(dA / 0.34f) * (dA / 0.34f))
                val hitB = exp(-(dB / 0.34f) * (dB / 0.34f))
                val hit = max(hitA, hitB) * (0.28f + 0.72f * min(amp * 1.35f + 0.15f, 1f)) * shimmerBoost
                val idx = r * columns + c
                if (hit > brightness[idx]) {
                    brightness[idx] = hit.coerceIn(0f, 1f)
                    freshness[idx] = max(freshness[idx], hit.coerceIn(0f, 1f))
                }
            }
        }
    }

    private fun smoothstep(a: Float, b: Float, x: Float): Float {
        val t = ((x - a) / (b - a)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
