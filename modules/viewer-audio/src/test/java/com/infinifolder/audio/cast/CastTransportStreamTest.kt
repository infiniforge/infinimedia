package com.infinifolder.audio.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CastTransportStreamTest {
    @Test fun segmentContainsProgramTablesAndBothElementaryStreams() {
        val mux = CastTransportStream()
        mux.video(ByteArray(400), 0)
        mux.audio(ByteArray(100), 0)
        val segment = mux.finish()
        assertEquals(0, segment.size % 188)
        val packets = segment.toList().chunked(188)
        assertTrue(packets.all { it[0].toInt() == 0x47 })
        fun pid(packet: List<Byte>) = ((packet[1].toInt() and 0x1f) shl 8) or (packet[2].toInt() and 0xff)
        assertEquals(listOf(0, 0x1000, 0x100, 0x100, 0x100, 0x101), packets.map(::pid))
        val video = packets.filter { pid(it) == 0x100 }
        assertEquals(listOf(0, 1, 2), video.map { it[3].toInt() and 15 })
        assertEquals(0x90, video.first()[5].toInt() and 0xff) // PCR and discontinuity
    }
}
