export interface RemoteCameraState {
    ready: boolean;
    front: boolean;
    canSwitch: boolean;
    zoom: number;
    minZoom: number;
    maxZoom: number;
    torch: boolean;
    hasFlash: boolean;
    exposureIndex: number;
    exposureMin: number;
    exposureMax: number;
    exposureStep: number;
    whiteBalance: string;
    supportedWhiteBalance: string[];
    quality: string;
    fps: number;
    supportedFps: number[];
    captureWidth: number;
    captureHeight: number;
    stabilization: boolean;
    stabilizationSupported: boolean;
    lowLight: boolean;
    orientationLock: string;
    aeLock: boolean;
    awbLock: boolean;
    focusLocked: boolean;
}

export interface RemoteDeviceStatus {
    model: string;
    battery: number;
    charging: boolean;
    temperatureC: number;
    thermal: string;
}

export interface RemoteEncoderStats {
    width: number;
    height: number;
    fps: number;
    bitrateKbps: number;
    codec: string;
    encoder: string;
    qualityLimitation: string;
}

export const defaultRemoteCameraState: RemoteCameraState = {
    ready: false,
    front: false,
    canSwitch: true,
    zoom: 1,
    minZoom: 1,
    maxZoom: 1,
    torch: false,
    hasFlash: false,
    exposureIndex: 0,
    exposureMin: 0,
    exposureMax: 0,
    exposureStep: 0,
    whiteBalance: 'auto',
    supportedWhiteBalance: ['auto'],
    quality: '720p',
    fps: 30,
    supportedFps: [30],
    captureWidth: 0,
    captureHeight: 0,
    stabilization: false,
    stabilizationSupported: false,
    lowLight: false,
    orientationLock: 'auto',
    aeLock: false,
    awbLock: false,
    focusLocked: false,
};

/**
 * Prefer hardware-accelerated H.264 on the video transceiver when available,
 * keeping all other codecs as fallbacks.
 */
export function preferH264Codec(transceiver: RTCRtpTransceiver): void {
    try {
        if (typeof RTCRtpReceiver === 'undefined' || !RTCRtpReceiver.getCapabilities) return;
        const caps = RTCRtpReceiver.getCapabilities('video');
        if (!caps?.codecs?.length || !transceiver.setCodecPreferences) return;

        const h264: RTCRtpCodec[] = [];
        const rest: RTCRtpCodec[] = [];
        for (const codec of caps.codecs) {
            if (codec.mimeType.toLowerCase() === 'video/h264') {
                h264.push(codec);
            } else {
                rest.push(codec);
            }
        }
        if (h264.length > 0) {
            transceiver.setCodecPreferences([...h264, ...rest]);
        }
    } catch {
        // Older Chromium builds or test environments may not support setCodecPreferences.
    }
}

/**
 * Adds Google WebRTC bitrate hints to every video codec fmtp line so LAN
 * streams start crisp instead of ramping up from 300 kbps.
 */
export function withLanBitrateHints(
    sdp: string,
    startKbps = 6000,
    minKbps = 1800,
    maxKbps = 25000,
): string {
    const lines = sdp.split(/\r?\n/);
    const hint = `x-google-start-bitrate=${startKbps};x-google-min-bitrate=${minKbps};x-google-max-bitrate=${maxKbps}`;
    const rtpmapRe = /^a=rtpmap:(\d+) (H264|VP8|VP9|AV1)\/90000/i;
    const fmtpRe = /^a=fmtp:(\d+) (.*)$/;

    const videoPayloads = new Set<string>();
    let inVideo = false;
    for (const line of lines) {
        if (line.startsWith('m=')) inVideo = line.startsWith('m=video');
        if (inVideo) {
            const match = line.match(rtpmapRe);
            if (match) videoPayloads.add(match[1]);
        }
    }
    if (videoPayloads.size === 0) return sdp;

    const withFmtp = new Set<string>();
    const out: string[] = [];

    for (const line of lines) {
        const match = line.match(fmtpRe);
        if (match && videoPayloads.has(match[1]) && !line.includes('x-google-start-bitrate')) {
            out.push(`${line};${hint}`);
            withFmtp.add(match[1]);
        } else {
            out.push(line);
        }
    }

    const missing = [...videoPayloads].filter(pt => !withFmtp.has(pt));
    if (missing.length === 0) return out.join('\r\n');

    const finalOut: string[] = [];
    for (const line of out) {
        finalOut.push(line);
        const match = line.match(rtpmapRe);
        if (match && missing.includes(match[1])) {
            finalOut.push(`a=fmtp:${match[1]} ${hint}`);
        }
    }
    return finalOut.join('\r\n');
}
