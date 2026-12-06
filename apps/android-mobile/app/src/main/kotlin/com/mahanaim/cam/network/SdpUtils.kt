package com.mahanaim.cam.network

/**
 * Small SDP helpers used to steer WebRTC towards LAN-grade video quality.
 */
object SdpUtils {

    private val RTPMAP = Regex("^a=rtpmap:(\\d+) (H264|VP8|VP9|AV1)/90000", RegexOption.IGNORE_CASE)
    private val FMTP = Regex("^a=fmtp:(\\d+) (.*)$")

    /**
     * Adds `x-google-*-bitrate` hints to every video codec in [sdp].
     *
     * Applied to the *remote* description on the sending side, these make the
     * encoder start at a high bitrate instead of ramping up from ~300 kbps
     * (which is why the first seconds of every stream used to look blurry),
     * and stop the bandwidth estimator from collapsing on short Wi-Fi hiccups.
     */
    fun withBitrateHints(sdp: String, startKbps: Int, minKbps: Int, maxKbps: Int): String {
        val lines = sdp.split(Regex("\r?\n"))
        val hint = "x-google-start-bitrate=$startKbps;x-google-min-bitrate=$minKbps;x-google-max-bitrate=$maxKbps"

        val videoPayloads = mutableSetOf<String>()
        var inVideo = false
        for (line in lines) {
            if (line.startsWith("m=")) inVideo = line.startsWith("m=video")
            if (inVideo) RTPMAP.find(line)?.let { videoPayloads += it.groupValues[1] }
        }
        if (videoPayloads.isEmpty()) return sdp

        val withFmtp = mutableSetOf<String>()
        val output = ArrayList<String>(lines.size + videoPayloads.size)

        for (line in lines) {
            val match = FMTP.find(line)
            if (match != null && match.groupValues[1] in videoPayloads && !line.contains("x-google-start-bitrate")) {
                output += "$line;$hint"
                withFmtp += match.groupValues[1]
            } else {
                output += line
            }
        }

        // Codecs without an fmtp line (usually VP8) get a new one.
        val missing = videoPayloads - withFmtp
        if (missing.isNotEmpty()) {
            val finalOutput = ArrayList<String>(output.size + missing.size)
            for (line in output) {
                finalOutput += line
                val match = RTPMAP.find(line)
                if (match != null && match.groupValues[1] in missing) {
                    finalOutput += "a=fmtp:${match.groupValues[1]} $hint"
                }
            }
            return finalOutput.joinToString("\r\n")
        }

        return output.joinToString("\r\n")
    }
}
