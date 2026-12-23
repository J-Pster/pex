package ly.anoma.hex.speech

import android.app.ActivityManager
import android.content.Context
import java.io.File
import java.util.Locale

internal enum class DeviceTier { Compact, Standard, Flagship }

internal data class DeviceProfile(
    val totalRamMb: Long,
    val totalCores: Int,
    val bigCores: Int,
    val hasDotProd: Boolean,
    val hasI8mm: Boolean,
    val tier: DeviceTier,
    val recommendedModel: LocalWhisperModel
) {
    val ramGbLabel: String
        get() = String.format(Locale.US, "%.1f GB RAM", totalRamMb / 1024.0)
}

/** Inspects device RAM, CPU topology, and ARM64 SIMD extensions (DotProd, i8mm)
 * to recommend the fastest high-accuracy on-device speech model for this phone. */
internal object DeviceAdvisor {
    private const val STANDARD_MIN_RAM_MB = 6_800L
    private const val FLAGSHIP_MIN_RAM_MB = 10_000L

    fun inspect(context: Context): DeviceProfile {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)

        val totalRamMb = (memInfo.totalMem / (1024L * 1024L)).coerceAtLeast(1024L)
        val totalCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(2)
        val bigCores = detectBigCores(totalCores)
        val cpuFeatures = readCpuFeatures()
        return classify(totalRamMb, totalCores, bigCores, cpuFeatures)
    }

    internal fun classify(
        totalRamMb: Long,
        totalCores: Int,
        bigCores: Int,
        cpuFeatures: String
    ): DeviceProfile {
        val safeCores = totalCores.coerceAtLeast(2)
        val safeBig = bigCores.coerceIn(1, safeCores)
        val tokens = cpuFeatures.lowercase(Locale.ROOT)
            .split(Regex("[\\s,:]+"))
            .filter { it.isNotEmpty() }
            .toSet()

        val hasDotProd = "asimddp" in tokens || "dotprod" in tokens
        val hasI8mm = "i8mm" in tokens

        val tier = when {
            totalRamMb >= FLAGSHIP_MIN_RAM_MB -> DeviceTier.Flagship
            totalRamMb >= STANDARD_MIN_RAM_MB -> DeviceTier.Standard
            else -> DeviceTier.Compact
        }

        val recommended = when (tier) {
            DeviceTier.Flagship, DeviceTier.Standard -> LocalWhisperModel.ParakeetV3
            DeviceTier.Compact -> LocalWhisperModel.Small
        }

        return DeviceProfile(
            totalRamMb = totalRamMb,
            totalCores = safeCores,
            bigCores = safeBig,
            hasDotProd = hasDotProd,
            hasI8mm = hasI8mm,
            tier = tier,
            recommendedModel = recommended
        )
    }

    private fun detectBigCores(totalCores: Int): Int {
        var minFreq = Long.MAX_VALUE
        var maxFreq = 0L
        val freqs = LongArray(totalCores)
        for (i in 0 until totalCores) {
            val f = File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq")
            val v = runCatching { if (f.canRead()) f.readText().trim().toLongOrNull() ?: 0L else 0L }.getOrDefault(0L)
            freqs[i] = v
            if (v > 0L) {
                if (v < minFreq) minFreq = v
                if (v > maxFreq) maxFreq = v
            }
        }
        if (maxFreq <= minFreq || minFreq == Long.MAX_VALUE) return (totalCores / 2).coerceAtLeast(1)
        val perf = freqs.count { it > minFreq }
        return if (perf > 0) perf else (totalCores / 2).coerceAtLeast(1)
    }

    private fun readCpuFeatures(): String = runCatching {
        val file = File("/proc/cpuinfo")
        if (!file.canRead()) return ""
        file.useLines { lines ->
            lines.firstOrNull { it.startsWith("Features", ignoreCase = true) }
                ?.substringAfter(':', "")?.trim().orEmpty()
        }
    }.getOrDefault("")
}
