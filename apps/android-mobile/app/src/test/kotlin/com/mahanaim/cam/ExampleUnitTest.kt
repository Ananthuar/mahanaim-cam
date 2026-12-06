package com.mahanaim.cam

import com.mahanaim.cam.camera.StreamQuality
import com.mahanaim.cam.network.SdpUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {
    @Test
    fun bitrateHintsAddedToVideoCodecs() {
        val sdp = listOf(
            "v=0",
            "m=video 9 UDP/TLS/RTP/SAVPF 96 98",
            "a=rtpmap:96 H264/90000",
            "a=fmtp:96 level-asymmetry-allowed=1;packetization-mode=1",
            "a=rtpmap:98 VP8/90000"
        ).joinToString("\r\n")

        val tuned = SdpUtils.withBitrateHints(sdp, 6000, 1800, 25000)
        assertTrue(tuned.contains("a=fmtp:96 level-asymmetry-allowed=1;packetization-mode=1;x-google-start-bitrate=6000;x-google-min-bitrate=1800;x-google-max-bitrate=25000"))
        assertTrue(tuned.contains("a=fmtp:98 x-google-start-bitrate=6000;x-google-min-bitrate=1800;x-google-max-bitrate=25000"))
    }

    @Test
    fun streamQualityScalesBitrateByFps() {
        assertEquals(6_000, StreamQuality.HD_720.maxBitrateKbps(30))
        assertEquals(9_600, StreamQuality.HD_720.maxBitrateKbps(60))
        assertEquals(12_000, StreamQuality.FHD_1080.maxBitrateKbps(30))
    }
}
