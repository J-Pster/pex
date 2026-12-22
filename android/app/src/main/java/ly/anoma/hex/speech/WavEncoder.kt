package ly.anoma.hex.speech

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Encodes 16-bit signed mono PCM samples into a standard RIFF/WAV byte array. */
internal object WavEncoder {
    const val HEADER_BYTES = 44

    fun encode(pcm: ShortArray, count: Int, sampleRate: Int = 16_000): ByteArray {
        val safeCount = count.coerceIn(0, pcm.size)
        val dataBytes = safeCount * 2
        val totalSize = HEADER_BYTES + dataBytes
        val out = ByteArrayOutputStream(totalSize)
        val header = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)

        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + dataBytes)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16) // PCM chunk size
        header.putShort(1) // PCM format
        header.putShort(1) // Mono
        header.putInt(sampleRate)
        header.putInt(sampleRate * 2) // Byte rate (sampleRate * channels * bytesPerSample)
        header.putShort(2) // Block align
        header.putShort(16) // Bits per sample
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(dataBytes)
        out.write(header.array())

        val sampleBuf = ByteArray(dataBytes)
        for (i in 0 until safeCount) {
            val s = pcm[i].toInt()
            sampleBuf[i * 2] = (s and 0xFF).toByte()
            sampleBuf[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
        }
        out.write(sampleBuf)
        return out.toByteArray()
    }
}
