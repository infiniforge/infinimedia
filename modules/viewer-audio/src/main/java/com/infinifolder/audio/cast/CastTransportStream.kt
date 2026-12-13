package com.infinifolder.audio.cast

import java.io.ByteArrayOutputStream

/** Packetizes the AVC Annex B and AAC-LC access units of one Cast HLS segment. */
internal class CastTransportStream {
    private val output = ByteArrayOutputStream()
    private val counters = IntArray(8192)

    init {
        section(0, byteArrayOf(0, 0xb0.toByte(), 13, 0, 1, 0xc1.toByte(), 0, 0, 0, 1, 0xf0.toByte(), 0))
        section(PMT, byteArrayOf(2, 0xb0.toByte(), 23, 0, 1, 0xc1.toByte(), 0, 0,
            0xe1.toByte(), 0, 0xf0.toByte(), 0,
            0x1b, 0xe1.toByte(), 0, 0xf0.toByte(), 0,
            0x0f, 0xe1.toByte(), 1, 0xf0.toByte(), 0))
    }

    fun video(annexB: ByteArray, presentationUs: Long) = pes(VIDEO, 0xe0, annexB, presentationUs)
    fun audio(aac: ByteArray, presentationUs: Long) = pes(AUDIO, 0xc0, adts(aac), presentationUs)
    fun finish(): ByteArray = output.toByteArray()

    private fun section(pid: Int, table: ByteArray) {
        var crc = -1
        for (byte in table) {
            crc = crc xor ((byte.toInt() and 255) shl 24)
            repeat(8) { crc = (crc shl 1) xor if (crc < 0) 0x04c11db7 else 0 }
        }
        val payload = ByteArrayOutputStream().apply {
            write(0) // payload-unit table pointer
            write(table)
            for (shift in 24 downTo 0 step 8) write(crc ushr shift)
        }.toByteArray()
        packets(pid, payload, null)
    }

    private fun pes(pid: Int, stream: Int, data: ByteArray, presentationUs: Long) {
        // Offset PTS from zero to leave room for decoder startup and PCR lead time.
        val pts = 90_000L + presentationUs * 9L / 100L
        val header = ByteArrayOutputStream(14 + data.size).apply {
            write(0); write(0); write(1); write(stream)
            val size = if (pid == VIDEO) 0 else data.size + 8
            write(size ushr 8); write(size)
            write(0x84); write(0x80); write(5)
            write((0x21 or ((pts ushr 29).toInt() and 0x0e)))
            write((pts ushr 22).toInt())
            write(((pts ushr 14).toInt() and 0xfe) or 1)
            write((pts ushr 7).toInt())
            write(((pts shl 1).toInt() and 0xfe) or 1)
            write(data)
        }
        packets(pid, header.toByteArray(), if (pid == VIDEO) pts - 9_000L else null)
    }

    private fun packets(pid: Int, payload: ByteArray, pcr: Long?) {
        var offset = 0
        while (offset < payload.size) {
            val clock = pcr.takeIf { offset == 0 }
            val discontinuity = counters[pid] == 0
            val maxPayload = when {
                clock != null -> 176
                discontinuity -> 182
                else -> 184
            }
            val count = minOf(payload.size - offset, maxPayload)
            val adaptationBytes = 184 - count
            output.write(0x47)
            output.write((pid ushr 8) or if (offset == 0) 0x40 else 0)
            output.write(pid)
            output.write((if (adaptationBytes > 0) 0x30 else 0x10) or (counters[pid]++ and 15))
            if (adaptationBytes > 0) {
                output.write(adaptationBytes - 1)
                if (adaptationBytes > 1) {
                    output.write((if (clock == null) 0 else 0x10) or if (discontinuity) 0x80 else 0)
                    if (clock != null) {
                        for (shift in 25 downTo 1 step 8) output.write((clock ushr shift).toInt())
                        output.write(((clock and 1L).toInt() shl 7) or 0x7e)
                        output.write(0)
                    }
                    repeat(adaptationBytes - if (clock == null) 2 else 8) { output.write(0xff) }
                }
            }
            output.write(payload, offset, count)
            offset += count
        }
    }

    private fun adts(data: ByteArray): ByteArray {
        val bytes = data.size + 7
        require(bytes <= 0x1fff)
        // MPEG-4 AAC-LC, 48 kHz, stereo, one raw data block, no CRC.
        return byteArrayOf(0xff.toByte(), 0xf1.toByte(), 0x4c,
            (0x80 or (bytes ushr 11)).toByte(), (bytes ushr 3).toByte(),
            (((bytes and 7) shl 5) or 0x1f).toByte(), 0xfc.toByte()) + data
    }

    private companion object {
        const val PMT = 0x1000
        const val VIDEO = 0x100
        const val AUDIO = 0x101
    }
}
