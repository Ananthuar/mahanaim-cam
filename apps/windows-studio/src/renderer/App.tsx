import React, { useCallback, useEffect, useRef, useState } from 'react';
import { QRCodeSVG } from 'qrcode.react';
import type { SignalingMessage } from '@mahanaim-cam/protocol';

import StatusBar from './components/StatusBar';
import churchLogoUrl from './assets/church-logo.png';
import {
    defaultStreamLogoConfig,
    drawChurchLogoOnCanvas,
    LOGO_WIDTH_PERCENT,
    type LogoPosition,
    type LogoSize,
    type StreamLogoConfig,
} from './lib/logoOverlay';
import {
    defaultRemoteCameraState,
    preferH264Codec,
    withLanBitrateHints,
    type RemoteCameraState,
    type RemoteDeviceStatus,
    type RemoteEncoderStats,
} from './lib/webrtcUtils';

interface AppState {
    signalingPort: number;
    obsSourcePort: number;
    connectedDevices: number;
    signalingRunning: boolean;
    lanAddresses: string[];
    loading: boolean;
    error: string | null;
}

interface StreamStats {
    width: number;
    height: number;
    fps: number;
    bitrate: number;
    packetsLost: number;
    jitter: number;
    framesDecoded: number;
}

const initialStats: StreamStats = {
    width: 0,
    height: 0,
    fps: 0,
    bitrate: 0,
    packetsLost: 0,
    jitter: 0,
    framesDecoded: 0,
};

const WB_LABELS: Record<string, string> = {
    auto: 'Auto',
    incandescent: 'Tungsten',
    fluorescent: 'Fluorescent',
    daylight: 'Daylight',
    cloudy: 'Cloudy',
};

function formatDuration(totalSeconds: number): string {
    const mins = Math.floor(totalSeconds / 60);
    const secs = totalSeconds % 60;
    return `${String(mins).padStart(2, '0')}:${String(secs).padStart(2, '0')}`;
}

export default function App() {
    const [appState, setAppState] = useState<AppState>({
        signalingPort: 8765,
        obsSourcePort: 8766,
        connectedDevices: 0,
        signalingRunning: false,
        lanAddresses: [],
        loading: true,
        error: null,
    });

    const [selectedAddress, setSelectedAddress] = useState('');
    const [copied, setCopied] = useState(false);
    const [obsCopied, setObsCopied] = useState(false);
    const [mjpegCopied, setMjpegCopied] = useState(false);
    const [showObsGuide, setShowObsGuide] = useState(false);
    const [pairedDevice, setPairedDevice] = useState('');
    const [streamStatus, setStreamStatus] = useState('Waiting for Android connection');
    const [toast, setToast] = useState<string | null>(null);

    const [stats, setStats] = useState<StreamStats>(initialStats);
    const [camera, setCamera] = useState<RemoteCameraState>(defaultRemoteCameraState);
    const [deviceStatus, setDeviceStatus] = useState<RemoteDeviceStatus | null>(null);
    const [encoderStats, setEncoderStats] = useState<RemoteEncoderStats | null>(null);
    const [controlReady, setControlReady] = useState(false);

    // Desktop preview / output adjustments
    const [brightness, setBrightness] = useState(100);
    const [contrast, setContrast] = useState(100);
    const [saturation, setSaturation] = useState(100);
    const [previewZoom, setPreviewZoom] = useState(1);
    const [mirrorH, setMirrorH] = useState(false);
    const [flipV, setFlipV] = useState(false);
    const [rotation, setRotation] = useState(0);
    const [logoConfig, setLogoConfig] = useState<StreamLogoConfig>(defaultStreamLogoConfig);

    // Studio helpers
    const [showStats, setShowStats] = useState(true);
    const [showGrid, setShowGrid] = useState(false);
    const [onAir, setOnAir] = useState(false);
    const [isRecording, setIsRecording] = useState(false);
    const [recordingSeconds, setRecordingSeconds] = useState(0);
    const [obsViewerCount, setObsViewerCount] = useState(0);
    const [mjpegClientCount, setMjpegClientCount] = useState(0);
    const [vcamStatus, setVcamStatus] = useState<VirtualCameraStatus | null>(null);
    const [focusRing, setFocusRing] = useState<{ x: number; y: number } | null>(null);

    const videoRef = useRef<HTMLVideoElement>(null);
    const peerConnectionRef = useRef<RTCPeerConnection | null>(null);
    const controlChannelRef = useRef<RTCDataChannel | null>(null);
    const remoteStreamRef = useRef<MediaStream | null>(null);
    const sessionIdRef = useRef<string | null>(null);
    const pendingIceCandidatesRef = useRef<RTCIceCandidateInit[]>([]);

    // OBS relay peers (viewerId -> RTCPeerConnection)
    const obsPeersRef = useRef<Map<string, RTCPeerConnection>>(new Map());
    const obsViewersRef = useRef<Set<string>>(new Set());

    // Local recording refs
    const recorderRef = useRef<MediaRecorder | null>(null);
    const recordingTimerRef = useRef<number | null>(null);
    const recordedChunksRef = useRef<Blob[]>([]);
    const logoImgRef = useRef<HTMLImageElement | null>(null);
    const logoConfigRef = useRef<StreamLogoConfig>(logoConfig);
    logoConfigRef.current = logoConfig;

    const previousBytesRef = useRef(0);
    const previousTimestampRef = useRef(0);

    const showToast = useCallback((message: string) => {
        setToast(message);
        window.setTimeout(() => {
            setToast(current => (current === message ? null : current));
        }, 2500);
    }, []);

    // --------------------------------------------------
    // PREVIEW / OBS VISUAL TRANSFORMS
    // --------------------------------------------------

    const previewFilter = [
        `brightness(${brightness}%)`,
        `contrast(${contrast}%)`,
        `saturate(${saturation}%)`,
    ].join(' ');

    const previewTransform = [
        `scale(${previewZoom * (mirrorH ? -1 : 1)}, ${previewZoom * (flipV ? -1 : 1)})`,
        rotation !== 0 ? `rotate(${rotation}deg)` : '',
    ]
        .filter(Boolean)
        .join(' ');

    const previewStyleRef = useRef({ filter: previewFilter, transform: previewTransform });
    previewStyleRef.current = { filter: previewFilter, transform: previewTransform };

    useEffect(() => {
        if (!window.mahanaim?.broadcastObsMessage) return;
        void window.mahanaim.broadcastObsMessage({
            type: 'STYLE_UPDATE',
            filter: previewFilter,
            transform: previewTransform,
        });
    }, [previewFilter, previewTransform]);

    useEffect(() => {
        const img = new Image();
        img.src = churchLogoUrl;
        logoImgRef.current = img;
    }, []);

    useEffect(() => {
        if (!window.mahanaim?.broadcastObsMessage) return;
        void window.mahanaim.broadcastObsMessage({
            type: 'LOGO_UPDATE',
            ...logoConfig,
        });
    }, [logoConfig]);

    // --------------------------------------------------
    // LOAD / REFRESH DESKTOP CONNECTION INFORMATION
    // --------------------------------------------------

    const loadConnectionInfo = useCallback(async () => {
        if (!window.mahanaim?.getConnectionInfo) {
            setAppState(prev => ({ ...prev, loading: false }));
            return;
        }
        try {
            const info = await window.mahanaim.getConnectionInfo();
            setAppState(prev => ({
                ...prev,
                signalingPort: info.signalingPort,
                obsSourcePort: info.obsSourcePort,
                signalingRunning: info.signalingRunning,
                lanAddresses: info.lanAddresses,
                loading: false,
                error: null,
            }));
            setSelectedAddress(prev =>
                prev && info.lanAddresses.includes(prev) ? prev : info.lanAddresses[0] ?? ''
            );
        } catch (error) {
            console.error('[Renderer] Connection information failed:', error);
            setAppState(prev => ({
                ...prev,
                loading: false,
                error: 'Unable to retrieve desktop connection information.',
            }));
        }
    }, []);

    useEffect(() => {
        void loadConnectionInfo();
    }, [loadConnectionInfo]);

    // --------------------------------------------------
    // SEND REMOTE CAMERA COMMANDS & TALLY TO PHONE
    // --------------------------------------------------

    const sendCameraCommand = useCallback((action: string, value?: unknown) => {
        const channel = controlChannelRef.current;
        if (!channel || channel.readyState !== 'open') return;
        try {
            channel.send(JSON.stringify({ type: 'cmd', action, value }));
        } catch (error) {
            console.warn('[Control] Command send failed:', error);
        }
    }, []);

    const sendTally = useCallback((nextOnAir: boolean, nextRecording: boolean) => {
        const channel = controlChannelRef.current;
        if (!channel || channel.readyState !== 'open') return;
        try {
            channel.send(JSON.stringify({ type: 'tally', onAir: nextOnAir, recording: nextRecording }));
        } catch {
            // Ignore transient channel errors.
        }
    }, []);

    useEffect(() => {
        if (controlReady) {
            sendTally(onAir, isRecording);
        }
    }, [controlReady, onAir, isRecording, sendTally]);

    // --------------------------------------------------
    // OBS BROWSER SOURCE WEBRTC RELAY
    // --------------------------------------------------

    const closeObsPeer = useCallback((viewerId: string) => {
        const pc = obsPeersRef.current.get(viewerId);
        if (pc) {
            pc.onicecandidate = null;
            pc.onconnectionstatechange = null;
            pc.close();
            obsPeersRef.current.delete(viewerId);
        }
    }, []);

    const closeAllObsPeers = useCallback(() => {
        for (const viewerId of [...obsPeersRef.current.keys()]) {
            closeObsPeer(viewerId);
        }
        if (window.mahanaim?.broadcastObsMessage) {
            void window.mahanaim.broadcastObsMessage({ type: 'STREAM_STOPPED' });
        }
    }, [closeObsPeer]);

    const publishStreamToObsViewer = useCallback(async (viewerId: string, stream: MediaStream) => {
        if (!window.mahanaim?.sendObsMessage) return;
        closeObsPeer(viewerId);

        const pc = new RTCPeerConnection({ iceServers: [] });
        obsPeersRef.current.set(viewerId, pc);

        for (const track of stream.getVideoTracks()) {
            pc.addTrack(track, stream);
        }

        pc.onicecandidate = event => {
            if (!event.candidate) return;
            void window.mahanaim.sendObsMessage(viewerId, {
                type: 'ICE_CANDIDATE',
                candidate: event.candidate.candidate,
                sdpMid: event.candidate.sdpMid,
                sdpMLineIndex: event.candidate.sdpMLineIndex,
            });
        };

        try {
            const offer = await pc.createOffer();
            await pc.setLocalDescription(offer);
            await window.mahanaim.sendObsMessage(viewerId, {
                type: 'SDP_OFFER',
                sdp: offer.sdp ?? '',
            });
            await window.mahanaim.sendObsMessage(viewerId, {
                type: 'STYLE_UPDATE',
                filter: previewStyleRef.current.filter,
                transform: previewStyleRef.current.transform,
            });
            await window.mahanaim.sendObsMessage(viewerId, {
                type: 'LOGO_UPDATE',
                ...logoConfigRef.current,
            });
        } catch (error) {
            console.warn('[OBS Relay] Failed to publish to viewer:', viewerId, error);
            closeObsPeer(viewerId);
        }
    }, [closeObsPeer]);

    useEffect(() => {
        if (!window.mahanaim?.onObsSignal) return;

        // Sync any already-open OBS viewers on mount.
        if (window.mahanaim.getObsViewers) {
            void window.mahanaim.getObsViewers().then(viewers => {
                viewers.forEach(id => obsViewersRef.current.add(id));
                setObsViewerCount(obsViewersRef.current.size);
            });
        }
        if (window.mahanaim.getObsMjpegCount) {
            void window.mahanaim.getObsMjpegCount().then(setMjpegClientCount);
        }
        if (window.mahanaim.getVirtualCameraStatus) {
            void window.mahanaim.getVirtualCameraStatus().then(setVcamStatus);
        }

        const unsubscribeVcam = window.mahanaim.onVirtualCameraStatus
            ? window.mahanaim.onVirtualCameraStatus(setVcamStatus)
            : () => {};

        const unsubscribe = window.mahanaim.onObsSignal(async signal => {
            switch (signal.type) {
                case 'VIEWER_JOINED': {
                    obsViewersRef.current.add(signal.viewerId);
                    setObsViewerCount(obsViewersRef.current.size);
                    if (remoteStreamRef.current) {
                        await publishStreamToObsViewer(signal.viewerId, remoteStreamRef.current);
                    }
                    break;
                }
                case 'VIEWER_LEFT': {
                    obsViewersRef.current.delete(signal.viewerId);
                    setObsViewerCount(obsViewersRef.current.size);
                    closeObsPeer(signal.viewerId);
                    break;
                }
                case 'OBS_TALLY': {
                    if (typeof signal.active === 'boolean') {
                        setOnAir(signal.active);
                    }
                    break;
                }
                case 'MJPEG_CLIENTS_CHANGED': {
                    setMjpegClientCount(signal.mjpegClientCount ?? 0);
                    break;
                }
                case 'SDP_ANSWER': {
                    const pc = obsPeersRef.current.get(signal.viewerId);
                    if (pc && signal.sdp) {
                        try {
                            await pc.setRemoteDescription({ type: 'answer', sdp: signal.sdp });
                        } catch (error) {
                            console.warn('[OBS Relay] Answer failed:', error);
                        }
                    }
                    break;
                }
                case 'ICE_CANDIDATE': {
                    const pc = obsPeersRef.current.get(signal.viewerId);
                    if (pc && signal.candidate) {
                        try {
                            await pc.addIceCandidate({
                                candidate: signal.candidate,
                                sdpMid: signal.sdpMid ?? undefined,
                                sdpMLineIndex: signal.sdpMLineIndex ?? undefined,
                            });
                        } catch {
                            // Ignore late ICE candidates.
                        }
                    }
                    break;
                }
                default:
                    break;
            }
        });

        return () => {
            unsubscribe();
            unsubscribeVcam();
        };
    }, [closeObsPeer, publishStreamToObsViewer]);

    // --------------------------------------------------
    // ON-DEMAND JPEG FRAME PUMP FOR OBS /video & VIRTUAL CAMERA
    // --------------------------------------------------

    const isStreaming = Boolean(pairedDevice);
    const framePumpActive = isStreaming && (mjpegClientCount > 0 || Boolean(vcamStatus?.running));

    useEffect(() => {
        if (!framePumpActive || !window.mahanaim?.pushObsFrame) return;

        let cancelled = false;
        let encoding = false;
        const canvas = document.createElement('canvas');
        const ctx = canvas.getContext('2d');

        const timer = window.setInterval(() => {
            if (cancelled || encoding || !ctx) return;
            const video = videoRef.current;
            if (!video || video.readyState < 2 || video.videoWidth === 0 || video.videoHeight === 0) return;

            const swap = rotation % 180 !== 0;
            const targetW = swap ? video.videoHeight : video.videoWidth;
            const targetH = swap ? video.videoWidth : video.videoHeight;
            if (canvas.width !== targetW || canvas.height !== targetH) {
                canvas.width = targetW;
                canvas.height = targetH;
            }

            ctx.save();
            ctx.filter = previewStyleRef.current.filter;
            ctx.translate(canvas.width / 2, canvas.height / 2);
            if (rotation !== 0) ctx.rotate((rotation * Math.PI) / 180);
            ctx.scale(mirrorH ? -1 : 1, flipV ? -1 : 1);
            ctx.drawImage(video, -video.videoWidth / 2, -video.videoHeight / 2);
            ctx.restore();
            drawChurchLogoOnCanvas(ctx, canvas.width, canvas.height, logoImgRef.current, logoConfigRef.current);

            encoding = true;
            canvas.toBlob(
                async blob => {
                    try {
                        if (blob && !cancelled) {
                            const buf = await blob.arrayBuffer();
                            window.mahanaim.pushObsFrame(new Uint8Array(buf));
                        }
                    } finally {
                        encoding = false;
                    }
                },
                'image/jpeg',
                0.88
            );
        }, 33);

        return () => {
            cancelled = true;
            window.clearInterval(timer);
        };
    }, [framePumpActive, mirrorH, flipV, rotation]);

    // --------------------------------------------------
    // LOCAL RECORDING & SNAPSHOT
    // --------------------------------------------------

    const stopRecording = useCallback(() => {
        if (recordingTimerRef.current !== null) {
            window.clearInterval(recordingTimerRef.current);
            recordingTimerRef.current = null;
        }
        const recorder = recorderRef.current;
        if (recorder && recorder.state !== 'inactive') {
            recorder.stop();
        }
        recorderRef.current = null;
        setIsRecording(false);
        setRecordingSeconds(0);
    }, []);

    const toggleRecording = useCallback(() => {
        if (isRecording) {
            stopRecording();
            return;
        }
        const stream = remoteStreamRef.current;
        const video = videoRef.current;
        if (!stream || !video || typeof MediaRecorder === 'undefined') {
            showToast('Recording unavailable');
            return;
        }

        const mimeType = [
            'video/webm;codecs=vp9',
            'video/webm;codecs=h264',
            'video/webm;codecs=vp8',
            'video/webm',
        ].find(type => MediaRecorder.isTypeSupported(type));

        try {
            // Composite live video + filters + minimal church logo so recordings carry the ministry brand.
            const recCanvas = document.createElement('canvas');
            const swap = rotation % 180 !== 0;
            recCanvas.width = Math.max(2, swap ? video.videoHeight : video.videoWidth) || 1280;
            recCanvas.height = Math.max(2, swap ? video.videoWidth : video.videoHeight) || 720;
            const recCtx = recCanvas.getContext('2d');

            const drawRecordingFrame = () => {
                if (!recCtx || !video || video.readyState < 2 || video.videoWidth === 0) return;
                const s = rotation % 180 !== 0;
                const tw = s ? video.videoHeight : video.videoWidth;
                const th = s ? video.videoWidth : video.videoHeight;
                if (recCanvas.width !== tw || recCanvas.height !== th) {
                    recCanvas.width = tw;
                    recCanvas.height = th;
                }
                recCtx.save();
                recCtx.filter = previewStyleRef.current.filter;
                recCtx.translate(recCanvas.width / 2, recCanvas.height / 2);
                if (rotation !== 0) recCtx.rotate((rotation * Math.PI) / 180);
                recCtx.scale(mirrorH ? -1 : 1, flipV ? -1 : 1);
                recCtx.drawImage(video, -video.videoWidth / 2, -video.videoHeight / 2);
                recCtx.restore();
                drawChurchLogoOnCanvas(recCtx, recCanvas.width, recCanvas.height, logoImgRef.current, logoConfigRef.current);
            };

            drawRecordingFrame();
            const recordStream = recCanvas.captureStream ? recCanvas.captureStream(30) : stream;
            if (recCanvas.captureStream) {
                recordingTimerRef.current = window.setInterval(drawRecordingFrame, 33);
            }

            recordedChunksRef.current = [];
            const recorder = new MediaRecorder(recordStream, {
                mimeType,
                videoBitsPerSecond: 8_000_000,
            });
            recorder.ondataavailable = event => {
                if (event.data.size > 0) recordedChunksRef.current.push(event.data);
            };
            recorder.onstop = () => {
                const blob = new Blob(recordedChunksRef.current, { type: mimeType ?? 'video/webm' });
                const url = URL.createObjectURL(blob);
                const timestamp = new Date().toISOString().replace(/[:.]/g, '-').slice(0, 19);
                const link = document.createElement('a');
                link.href = url;
                link.download = `mahanaim-cam-${timestamp}.webm`;
                link.click();
                window.setTimeout(() => URL.revokeObjectURL(url), 5000);
                showToast('Recording saved (.webm)');
            };
            recorder.start(1000);
            recorderRef.current = recorder;
            setIsRecording(true);
            setRecordingSeconds(0);
            showToast('Recording started');
        } catch (error) {
            console.error('[Recorder] Failed to start:', error);
            showToast('Unable to start recording');
        }
    }, [flipV, isRecording, mirrorH, rotation, showToast, stopRecording]);

    useEffect(() => {
        if (!isRecording) return;
        const timer = window.setInterval(() => {
            setRecordingSeconds(s => s + 1);
        }, 1000);
        return () => window.clearInterval(timer);
    }, [isRecording]);

    const captureSnapshot = useCallback(() => {
        const video = videoRef.current;
        if (!video || video.videoWidth === 0 || video.videoHeight === 0) {
            showToast('No video frame to capture');
            return;
        }
        const canvas = document.createElement('canvas');
        const swap = rotation % 180 !== 0;
        canvas.width = swap ? video.videoHeight : video.videoWidth;
        canvas.height = swap ? video.videoWidth : video.videoHeight;
        const ctx = canvas.getContext('2d');
        if (!ctx) return;

        ctx.save();
        ctx.filter = previewFilter;
        ctx.translate(canvas.width / 2, canvas.height / 2);
        if (rotation !== 0) ctx.rotate((rotation * Math.PI) / 180);
        ctx.scale(mirrorH ? -1 : 1, flipV ? -1 : 1);
        ctx.drawImage(video, -video.videoWidth / 2, -video.videoHeight / 2);
        ctx.restore();
        drawChurchLogoOnCanvas(ctx, canvas.width, canvas.height, logoImgRef.current, logoConfigRef.current);

        const timestamp = new Date().toISOString().replace(/[:.]/g, '-').slice(0, 19);
        const link = document.createElement('a');
        link.href = canvas.toDataURL('image/png');
        link.download = `mahanaim-snapshot-${timestamp}.png`;
        link.click();
        showToast('Snapshot saved (.png)');
    }, [flipV, mirrorH, previewFilter, rotation, showToast]);

    // --------------------------------------------------
    // CLOSE WEBRTC
    // --------------------------------------------------

    const closeWebRTC = useCallback(() => {
        stopRecording();
        closeAllObsPeers();

        if (controlChannelRef.current) {
            controlChannelRef.current.onopen = null;
            controlChannelRef.current.onclose = null;
            controlChannelRef.current.onmessage = null;
            controlChannelRef.current.close();
            controlChannelRef.current = null;
        }
        setControlReady(false);

        const peerConnection = peerConnectionRef.current;
        if (peerConnection) {
            peerConnection.ontrack = null;
            peerConnection.onicecandidate = null;
            peerConnection.onconnectionstatechange = null;
            peerConnection.close();
        }

        peerConnectionRef.current = null;
        remoteStreamRef.current = null;
        sessionIdRef.current = null;
        pendingIceCandidatesRef.current = [];
        previousBytesRef.current = 0;
        previousTimestampRef.current = 0;

        setStats(initialStats);
        setCamera(defaultRemoteCameraState);
        setDeviceStatus(null);
        setEncoderStats(null);

        if (videoRef.current) {
            videoRef.current.srcObject = null;
        }
    }, [closeAllObsPeers, stopRecording]);

    // --------------------------------------------------
    // START WEBRTC
    // --------------------------------------------------

    const startWebRTC = useCallback(async (sessionId: string) => {
        try {
            closeWebRTC();
            sessionIdRef.current = sessionId;

            const peerConnection = new RTCPeerConnection({ iceServers: [] });
            peerConnectionRef.current = peerConnection;

            // Bidirectional control channel for remote camera controls & tally.
            const controlChannel = peerConnection.createDataChannel('control', { ordered: true });
            controlChannelRef.current = controlChannel;

            controlChannel.onopen = () => {
                setControlReady(true);
                controlChannel.send(JSON.stringify({ type: 'cmd', action: 'requestState' }));
            };
            controlChannel.onclose = () => {
                setControlReady(false);
            };
            controlChannel.onmessage = event => {
                try {
                    const data = JSON.parse(String(event.data));
                    if (data.type === 'state') {
                        if (data.camera) setCamera(prev => ({ ...prev, ...data.camera }));
                        if (data.device) setDeviceStatus(data.device);
                        if (data.stats) setEncoderStats(data.stats);
                    }
                } catch {
                    // Ignore malformed state payloads.
                }
            };

            peerConnection.ontrack = event => {
                const stream = event.streams[0] ?? new MediaStream([event.track]);
                remoteStreamRef.current = stream;

                if (videoRef.current) {
                    videoRef.current.srcObject = stream;
                    void videoRef.current.play().catch(error => {
                        console.warn('[WebRTC] Video autoplay:', error);
                    });
                }

                // Publish live track to all waiting OBS Browser Source viewers.
                for (const viewerId of obsViewersRef.current) {
                    void publishStreamToObsViewer(viewerId, stream);
                }

                setStreamStatus('Receiving camera stream');
            };

            peerConnection.onicecandidate = event => {
                if (!event.candidate || sessionIdRef.current !== sessionId) return;

                const message: SignalingMessage = {
                    type: 'ICE_CANDIDATE',
                    sessionId,
                    candidate: event.candidate.candidate,
                    sdpMid: event.candidate.sdpMid ?? '',
                    sdpMLineIndex: event.candidate.sdpMLineIndex ?? 0,
                };
                void window.mahanaim.sendSignalingMessage(message);
            };

            peerConnection.onconnectionstatechange = () => {
                const state = peerConnection.connectionState;
                switch (state) {
                    case 'connected':
                        setStreamStatus('Video connection established');
                        break;
                    case 'connecting':
                        setStreamStatus('Establishing video connection...');
                        break;
                    case 'disconnected':
                        setStreamStatus('Connection interrupted');
                        break;
                    case 'failed':
                        setStreamStatus('Video connection failed');
                        break;
                    case 'closed':
                        setStreamStatus('Video connection closed');
                        break;
                }
            };

            const transceiver = peerConnection.addTransceiver('video', { direction: 'recvonly' });
            preferH264Codec(transceiver);

            const offer = await peerConnection.createOffer();
            await peerConnection.setLocalDescription(offer);

            if (sessionIdRef.current !== sessionId) return;

            const tunedSdp = withLanBitrateHints(offer.sdp ?? '');
            const message: SignalingMessage = {
                type: 'SDP_OFFER',
                sessionId,
                sdp: tunedSdp,
            };

            const sent = await window.mahanaim.sendSignalingMessage(message);
            if (!sent) throw new Error('Unable to send WebRTC offer.');

            setStreamStatus('Waiting for Android video response...');
        } catch (error) {
            console.error('[WebRTC] Failed to start:', error);
            setStreamStatus('Unable to start video connection');
        }
    }, [closeWebRTC, publishStreamToObsViewer]);

    // --------------------------------------------------
    // ANDROID SIGNALING MESSAGES
    // --------------------------------------------------

    useEffect(() => {
        if (!window.mahanaim?.onSignalingMessage) return;

        const unsubscribe = window.mahanaim.onSignalingMessage(
            async (message: SignalingMessage) => {
                switch (message.type) {
                    case 'PAIR_REQUEST': {
                        setPairedDevice(message.deviceName);
                        setAppState(prev => ({ ...prev, connectedDevices: 1 }));
                        setStreamStatus('Android paired. Preparing video...');
                        break;
                    }
                    case 'PAIR_ACCEPT': {
                        setStreamStatus('Pairing successful. Starting WebRTC...');
                        await startWebRTC(message.sessionId);
                        break;
                    }
                    case 'SDP_ANSWER': {
                        const peerConnection = peerConnectionRef.current;
                        if (!peerConnection || message.sessionId !== sessionIdRef.current) return;
                        try {
                            await peerConnection.setRemoteDescription({
                                type: 'answer',
                                sdp: withLanBitrateHints(message.sdp),
                            });
                            const pending = pendingIceCandidatesRef.current;
                            pendingIceCandidatesRef.current = [];
                            for (const candidate of pending) {
                                await peerConnection.addIceCandidate(candidate);
                            }
                            setStreamStatus('WebRTC answer received. Connecting...');
                        } catch (error) {
                            console.error('[WebRTC] SDP answer failed:', error);
                            setStreamStatus('Failed to process video response');
                        }
                        break;
                    }
                    case 'ICE_CANDIDATE': {
                        if (message.sessionId !== sessionIdRef.current) return;
                        const candidate: RTCIceCandidateInit = {
                            candidate: message.candidate,
                            sdpMid: message.sdpMid,
                            sdpMLineIndex: message.sdpMLineIndex,
                        };
                        const peerConnection = peerConnectionRef.current;
                        if (!peerConnection || !peerConnection.remoteDescription) {
                            pendingIceCandidatesRef.current.push(candidate);
                            break;
                        }
                        try {
                            await peerConnection.addIceCandidate(candidate);
                        } catch (error) {
                            console.error('[WebRTC] ICE candidate failed:', error);
                        }
                        break;
                    }
                    case 'SESSION_END': {
                        if (message.sessionId !== sessionIdRef.current) return;
                        closeWebRTC();
                        setPairedDevice('');
                        setAppState(prev => ({ ...prev, connectedDevices: 0 }));
                        setStreamStatus('Android disconnected');
                        break;
                    }
                    default:
                        break;
                }
            }
        );

        return unsubscribe;
    }, [closeWebRTC, startWebRTC]);

    // --------------------------------------------------
    // WEBRTC RECEIVER STATISTICS
    // --------------------------------------------------

    useEffect(() => {
        const timer = window.setInterval(async () => {
            const connection = peerConnectionRef.current;
            if (!connection || connection.connectionState !== 'connected') return;

            try {
                const report = await connection.getStats();
                let receivedBytes = 0;
                let timestamp = 0;
                const nextStats: StreamStats = { ...initialStats };

                report.forEach(stat => {
                    if (stat.type === 'inbound-rtp' && stat.kind === 'video' && !stat.isRemote) {
                        nextStats.width = stat.frameWidth ?? 0;
                        nextStats.height = stat.frameHeight ?? 0;
                        nextStats.fps = stat.framesPerSecond ?? 0;
                        nextStats.packetsLost = stat.packetsLost ?? 0;
                        nextStats.jitter = stat.jitter ? stat.jitter * 1000 : 0;
                        nextStats.framesDecoded = stat.framesDecoded ?? 0;
                        receivedBytes = stat.bytesReceived ?? 0;
                        timestamp = stat.timestamp ?? 0;
                    }
                });

                if (previousTimestampRef.current > 0 && timestamp > previousTimestampRef.current) {
                    const elapsed = (timestamp - previousTimestampRef.current) / 1000;
                    const byteDifference = receivedBytes - previousBytesRef.current;
                    nextStats.bitrate = Math.max(0, Math.round((byteDifference * 8) / elapsed / 1000));
                }

                previousBytesRef.current = receivedBytes;
                previousTimestampRef.current = timestamp;
                setStats(nextStats);
            } catch {
                // Ignore transient stats errors.
            }
        }, 1000);

        return () => window.clearInterval(timer);
    }, []);

    useEffect(() => {
        return () => closeWebRTC();
    }, [closeWebRTC]);

    // --------------------------------------------------
    // CLICK-TO-FOCUS ON DESKTOP MONITOR
    // --------------------------------------------------

    function handleVideoClick(event: React.MouseEvent<HTMLDivElement>) {
        if (!controlReady || !videoRef.current) return;
        const rect = event.currentTarget.getBoundingClientRect();
        if (rect.width <= 0 || rect.height <= 0) return;

        const relX = Math.min(1, Math.max(0, (event.clientX - rect.left) / rect.width));
        const relY = Math.min(1, Math.max(0, (event.clientY - rect.top) / rect.height));
        const targetX = mirrorH ? 1 - relX : relX;
        const targetY = flipV ? 1 - relY : relY;

        setFocusRing({ x: relX * 100, y: relY * 100 });
        window.setTimeout(() => setFocusRing(null), 1200);
        sendCameraCommand('focusAt', { x: targetX, y: targetY });
    }

    // --------------------------------------------------
    // QR CODE & HELPERS
    // --------------------------------------------------

    const connectionUrl = selectedAddress
        ? `ws://${selectedAddress}:${appState.signalingPort}`
        : '';

    const obsUrl = `http://localhost:${appState.obsSourcePort}?fit=cover&bg=transparent`;
    const mjpegUrl = `http://localhost:${appState.obsSourcePort}/video`;

    const pairingPayload = connectionUrl
        ? JSON.stringify({
            type: 'MAHANAIM_CAM_PAIR',
            version: 1,
            url: connectionUrl,
        })
        : '';

    async function copyText(text: string, onSuccess: () => void) {
        if (!text) return;
        try {
            await navigator.clipboard.writeText(text);
            onSuccess();
        } catch (error) {
            console.error('[Renderer] Clipboard copy failed:', error);
        }
    }

    function resetAdjustments() {
        setBrightness(100);
        setContrast(100);
        setSaturation(100);
        setPreviewZoom(1);
        setMirrorH(false);
        setFlipV(false);
        setRotation(0);
    }

    const zoomPresets = [1, 2, 3, 5].filter(z => z <= Math.max(1, camera.maxZoom));
    const evValue = camera.exposureIndex * camera.exposureStep;

    // --------------------------------------------------
    // UI
    // --------------------------------------------------

    return (
        <div className="app-layout">
            {/* TOP HEADER */}
            <header className="app-header">
                <div className="brand">
                    <div className="brand__mark">✦</div>
                    <div>
                        <div className="brand__name">MAHANAIM CAM</div>
                        <div className="brand__subtitle">DESKTOP STUDIO</div>
                    </div>
                </div>

                <div className="header-center">
                    <span
                        className="header-center__dot"
                        style={{ background: onAir ? 'var(--danger)' : isStreaming ? 'var(--success)' : 'var(--gold)' }}
                    />
                    {onAir ? 'ON AIR' : isStreaming ? 'CAMERA CONNECTED' : 'READY TO CONNECT'}
                </div>

                <div className="header-actions">
                    <button
                        className={`tally-btn ${onAir ? 'tally-btn--active' : ''}`}
                        onClick={() => setOnAir(v => !v)}
                        disabled={!isStreaming}
                        title="Light up red ON AIR tally border on the phone"
                    >
                        <span className="tally-btn__dot" />
                        {onAir ? 'ON AIR' : 'Tally OFF'}
                    </button>
                    <div className="header-version">v1.0.0</div>
                </div>
            </header>

            {toast && <div className="studio-toast">{toast}</div>}

            {/* THREE-PANEL WORKSPACE */}
            <main className="studio-layout">
                {/* LEFT: CONNECTION MANAGER */}
                <aside className="panel connection-panel">
                    <div className="panel-heading">
                        <div>
                            <span className="eyebrow">CONNECTION</span>
                            <h2>Connection manager</h2>
                        </div>
                        <button
                            className="icon-button"
                            onClick={() => void loadConnectionInfo()}
                            title="Refresh network interfaces (Wi-Fi / USB Tethering)"
                        >
                            ↻
                        </button>
                    </div>

                    <div className="connection-mode">
                        <span className="connection-mode__icon">⌁</span>
                        <div>
                            <strong>Wi-Fi / USB Tether</strong>
                            <small>Local network</small>
                        </div>
                        <span className="mode-indicator">●</span>
                    </div>

                    {appState.lanAddresses.length > 1 && (
                        <div className="field-group">
                            <label htmlFor="network-address">NETWORK INTERFACE</label>
                            <select
                                id="network-address"
                                value={selectedAddress}
                                onChange={event => setSelectedAddress(event.target.value)}
                            >
                                {appState.lanAddresses.map(address => (
                                    <option key={address} value={address}>
                                        {address}
                                    </option>
                                ))}
                            </select>
                        </div>
                    )}

                    <div className="connection-address">
                        <span className="eyebrow">DESKTOP ADDRESS</span>
                        <strong>{selectedAddress || 'Detecting network...'}</strong>
                        <small>Port {appState.signalingPort}</small>
                    </div>

                    <div className="connection-status">
                        <span className={`status-pill ${isStreaming ? 'status-pill--online' : ''}`}>
                            <span />
                            {isStreaming ? 'CONNECTED' : appState.signalingRunning ? 'SERVER READY' : 'OFFLINE'}
                        </span>
                    </div>

                    <div className="qr-section">
                        <div className="qr-section__heading">PAIR YOUR PHONE</div>

                        {appState.loading ? (
                            <div className="qr-placeholder">Loading...</div>
                        ) : appState.error ? (
                            <div className="qr-placeholder qr-placeholder--error">{appState.error}</div>
                        ) : appState.signalingRunning && pairingPayload ? (
                            <div className="qr-code">
                                <QRCodeSVG value={pairingPayload} size={172} level="M" includeMargin />
                            </div>
                        ) : (
                            <div className="qr-placeholder">Desktop signaling server unavailable.</div>
                        )}

                        <p>Scan with MAHANAIM CAM on Android or enter the address above.</p>

                        <button
                            className="button button--secondary button--full"
                            onClick={() => copyText(connectionUrl, () => {
                                setCopied(true);
                                window.setTimeout(() => setCopied(false), 2000);
                            })}
                            disabled={!connectionUrl}
                        >
                            {copied ? '✓ Copied' : 'Copy connection address'}
                        </button>
                    </div>

                    <div className="connected-device" data-testid="device-panel">
                        <span className="eyebrow">CONNECTED DEVICE</span>

                        {isStreaming ? (
                            <div className="device-info">
                                <div className="device-avatar">▣</div>
                                <div style={{ minWidth: 0, flex: 1 }}>
                                    <strong>{pairedDevice}</strong>
                                    <small>{streamStatus}</small>
                                    {deviceStatus && deviceStatus.battery >= 0 && (
                                        <small className="device-health">
                                            🔋 {deviceStatus.battery}%{deviceStatus.charging ? '⚡' : ''} · {Math.round(deviceStatus.temperatureC)}°C
                                            {deviceStatus.thermal !== 'Normal' ? ` · ${deviceStatus.thermal}` : ''}
                                        </small>
                                    )}
                                </div>
                                <span className="device-online" />
                            </div>
                        ) : (
                            <div className="device-empty">
                                <span>▣</span>
                                <p>Waiting for Android connection</p>
                            </div>
                        )}
                    </div>

                    <div className="connection-footer">
                        <span>LOCAL NETWORK ONLY</span>
                        <span>● PRIVATE</span>
                    </div>
                </aside>

                {/* CENTRE: LIVE STUDIO */}
                <section className="studio-center">
                    <div className="studio-titlebar">
                        <div>
                            <span className="eyebrow">PRODUCTION MONITOR</span>
                            <h1>Live Studio</h1>
                        </div>

                        <div className="titlebar-badges">
                            {isRecording && (
                                <div className="rec-badge">
                                    <span />
                                    REC {formatDuration(recordingSeconds)}
                                </div>
                            )}
                            <div className={`live-badge ${isStreaming ? 'live-badge--active' : ''}`}>
                                <span />
                                {onAir ? 'ON AIR' : isStreaming ? 'LIVE STREAMING' : 'STANDBY'}
                            </div>
                        </div>
                    </div>

                    <div className={`video-card ${onAir ? 'video-card--onair' : ''}`}>
                        <div
                            className="video-viewport"
                            onClick={handleVideoClick}
                            title={controlReady ? 'Click anywhere to focus phone camera' : undefined}
                        >
                            <video
                                ref={videoRef}
                                autoPlay
                                playsInline
                                muted
                                className="live-video"
                                style={{
                                    display: isStreaming ? 'block' : 'none',
                                    filter: previewFilter,
                                    transform: previewTransform,
                                }}
                            />

                            {!isStreaming && (
                                <div className="video-placeholder">
                                    <div className="placeholder-symbol">✦</div>
                                    <h2>MAHANAIM CAM</h2>
                                    <p>Your phone camera will appear here.</p>
                                    <div className="placeholder-instruction">
                                        Scan the QR code on the left to connect your phone.
                                    </div>
                                    {appState.error && <p className="error-message">{appState.error}</p>}
                                </div>
                            )}

                            {isStreaming && showGrid && (
                                <div className="framing-grid" aria-hidden="true">
                                    <span className="framing-grid__v1" />
                                    <span className="framing-grid__v2" />
                                    <span className="framing-grid__h1" />
                                    <span className="framing-grid__h2" />
                                    <span className="framing-grid__cross" />
                                </div>
                            )}

                            {focusRing && (
                                <div
                                    className="focus-reticle"
                                    style={{ left: `${focusRing.x}%`, top: `${focusRing.y}%` }}
                                />
                            )}

                            {isStreaming && (
                                <div
                                    className={`stream-logo-bug ${logoConfig.backdrop ? '' : 'stream-logo-bug--bare'}`}
                                    style={{
                                        top: logoConfig.position.startsWith('top') ? '2.5%' : 'auto',
                                        bottom: logoConfig.position.startsWith('bottom') ? '2.5%' : 'auto',
                                        left: logoConfig.position.endsWith('left') ? '2%' : 'auto',
                                        right: logoConfig.position.endsWith('right') ? '2%' : 'auto',
                                        width: `${LOGO_WIDTH_PERCENT[logoConfig.size]}%`,
                                        opacity: logoConfig.opacity,
                                    }}
                                >
                                    <img src={churchLogoUrl} alt="Mahanaim Gospel Ministries" />
                                </div>
                            )}

                            {isStreaming && (
                                <>
                                    <div className="video-overlay video-overlay--top">
                                        <div className="device-label">
                                            <span className="device-online" />
                                            {pairedDevice}
                                            {deviceStatus && deviceStatus.battery >= 0 && (
                                                <span className="device-label__meta">
                                                    · {deviceStatus.battery}%{deviceStatus.charging ? '⚡' : ''}
                                                </span>
                                            )}
                                        </div>
                                        <div className="video-state">{streamStatus}</div>
                                    </div>

                                    {showStats && (
                                        <div className="stats-overlay">
                                            <div className="stats-overlay__title">LIVE STREAM STATS</div>
                                            <div>
                                                Resolution: {stats.width || '—'} × {stats.height || '—'}
                                            </div>
                                            <div>Frame rate: {stats.fps.toFixed(1)} FPS</div>
                                            <div>
                                                Bitrate:{' '}
                                                {stats.bitrate >= 1000
                                                    ? `${(stats.bitrate / 1000).toFixed(2)} Mbps`
                                                    : `${stats.bitrate} kbps`}
                                            </div>
                                            {encoderStats?.codec && <div>Codec: {encoderStats.codec}</div>}
                                            <div>Packets lost: {stats.packetsLost}</div>
                                            <div>Jitter: {stats.jitter.toFixed(1)} ms</div>
                                            {encoderStats?.qualityLimitation &&
                                                encoderStats.qualityLimitation !== 'none' && (
                                                    <div style={{ color: 'var(--gold)' }}>
                                                        Limit: {encoderStats.qualityLimitation}
                                                    </div>
                                                )}
                                        </div>
                                    )}
                                </>
                            )}
                        </div>

                        <div className="video-toolbar">
                            <div className="video-toolbar__left">
                                <span className="toolbar-indicator" />
                                <span>
                                    {isStreaming
                                        ? controlReady
                                            ? 'WebRTC live · Click monitor to focus phone'
                                            : 'Receiving video over WebRTC'
                                        : 'Waiting for video source'}
                                </span>
                            </div>

                            <div className="video-toolbar__actions">
                                {camera.focusLocked && (
                                    <button
                                        className="text-button"
                                        onClick={() => sendCameraCommand('resetFocus')}
                                    >
                                        Reset AF
                                    </button>
                                )}
                                <button
                                    className="text-button"
                                    onClick={() => setShowGrid(v => !v)}
                                >
                                    {showGrid ? 'Hide grid' : 'Grid'}
                                </button>
                                <button
                                    className="text-button"
                                    onClick={() => setShowStats(value => !value)}
                                >
                                    {showStats ? 'Hide stats' : 'Show stats'}
                                </button>
                            </div>
                        </div>
                    </div>

                    {/* QUICK ACTIONS */}
                    <div className="quick-actions panel">
                        <div className="panel-heading">
                            <div>
                                <span className="eyebrow">STUDIO TOOLS</span>
                                <h2>Quick actions</h2>
                            </div>
                        </div>

                        <div className="quick-actions__grid">
                            <button
                                className={`quick-action ${isRecording ? 'quick-action--danger' : ''}`}
                                onClick={toggleRecording}
                                disabled={!isStreaming}
                            >
                                <span className="quick-action__icon">{isRecording ? '■' : '●'}</span>
                                <strong>{isRecording ? 'Stop REC' : 'Record'}</strong>
                                <small>{isRecording ? formatDuration(recordingSeconds) : 'Save WebM video'}</small>
                            </button>

                            <button
                                className="quick-action"
                                onClick={captureSnapshot}
                                disabled={!isStreaming}
                            >
                                <span className="quick-action__icon">◎</span>
                                <strong>Snapshot</strong>
                                <small>Save PNG frame</small>
                            </button>

                            <button
                                className="quick-action"
                                onClick={() => void window.mahanaim?.openProjectorWindow?.()}
                            >
                                <span className="quick-action__icon">⬚</span>
                                <strong>Clean feed</strong>
                                <small>Projector / pop-out</small>
                            </button>

                            <button
                                className="quick-action"
                                onClick={() => setMirrorH(v => !v)}
                                disabled={!isStreaming}
                            >
                                <span className="quick-action__icon">⇄</span>
                                <strong>{mirrorH ? 'Unmirror' : 'Mirror H'}</strong>
                                <small>Flip horizontally</small>
                            </button>

                            <button
                                className="quick-action"
                                onClick={() => setRotation(r => (r + 90) % 360)}
                                disabled={!isStreaming}
                            >
                                <span className="quick-action__icon">⟳</span>
                                <strong>Rotate {rotation}°</strong>
                                <small>90° step rotation</small>
                            </button>

                            <button
                                className="quick-action"
                                onClick={() => setFlipV(v => !v)}
                                disabled={!isStreaming}
                            >
                                <span className="quick-action__icon">⇅</span>
                                <strong>{flipV ? 'Unflip V' : 'Flip V'}</strong>
                                <small>Invert vertically</small>
                            </button>

                            <button
                                className="quick-action"
                                onClick={() => setShowGrid(v => !v)}
                            >
                                <span className="quick-action__icon">⊞</span>
                                <strong>Framing grid</strong>
                                <small>{showGrid ? 'Rule of thirds ON' : 'Rule of thirds OFF'}</small>
                            </button>

                            <button
                                className="quick-action"
                                onClick={resetAdjustments}
                            >
                                <span className="quick-action__icon">⟲</span>
                                <strong>Reset view</strong>
                                <small>Restore look</small>
                            </button>
                        </div>
                    </div>
                </section>

                {/* RIGHT: REMOTE CAMERA + IMAGE + OBS */}
                <aside className="right-panel">
                    {/* REMOTE PHONE CAMERA CONTROLS */}
                    <section className="panel camera-panel">
                        <div className="panel-heading">
                            <div>
                                <span className="eyebrow">REMOTE HARDWARE</span>
                                <h2>Phone camera</h2>
                            </div>
                            <span className={`output-status ${controlReady ? '' : 'output-status--muted'}`}>
                                {controlReady ? 'LINKED' : 'OFFLINE'}
                            </span>
                        </div>

                        <div className="remote-btn-row">
                            <button
                                className="button button--secondary"
                                disabled={!controlReady || !camera.canSwitch}
                                onClick={() => sendCameraCommand('switchCamera')}
                            >
                                ⇄ {camera.front ? 'Front' : 'Rear'}
                            </button>
                            <button
                                className={`button ${camera.torch ? 'button--gold' : 'button--secondary'}`}
                                disabled={!controlReady || !camera.hasFlash}
                                onClick={() => sendCameraCommand('setTorch', !camera.torch)}
                            >
                                ☀ {camera.torch ? 'Torch ON' : 'Torch'}
                            </button>
                        </div>

                        {/* Hardware Zoom */}
                        <div className="adjustment-slider">
                            <div className="adjustment-slider__heading">
                                <label>Optical / Digital Zoom</label>
                                <span>{camera.zoom.toFixed(1)}×</span>
                            </div>
                            <input
                                type="range"
                                min={camera.minZoom}
                                max={Math.max(camera.minZoom + 0.1, camera.maxZoom)}
                                step={0.1}
                                value={camera.zoom}
                                disabled={!controlReady || camera.maxZoom <= 1.05}
                                onChange={e => sendCameraCommand('setZoom', Number(e.target.value))}
                            />
                            {zoomPresets.length > 1 && (
                                <div className="chip-row">
                                    {zoomPresets.map(z => (
                                        <button
                                            key={z}
                                            className={`chip ${Math.abs(camera.zoom - z) < 0.15 ? 'chip--active' : ''}`}
                                            disabled={!controlReady}
                                            onClick={() => sendCameraCommand('setZoom', z)}
                                        >
                                            {z}×
                                        </button>
                                    ))}
                                </div>
                            )}
                        </div>

                        {/* Quality & FPS */}
                        <div className="remote-group">
                            <span className="eyebrow">RESOLUTION & FPS</span>
                            <div className="chip-row">
                                {['480p', '720p', '1080p'].map(q => (
                                    <button
                                        key={q}
                                        className={`chip ${camera.quality === q ? 'chip--active' : ''}`}
                                        disabled={!controlReady}
                                        onClick={() => sendCameraCommand('setQuality', q)}
                                    >
                                        {q}
                                    </button>
                                ))}
                            </div>
                            {camera.supportedFps.length > 1 && (
                                <div className="chip-row">
                                    {camera.supportedFps.map(fps => (
                                        <button
                                            key={fps}
                                            className={`chip ${camera.fps === fps ? 'chip--active' : ''}`}
                                            disabled={!controlReady}
                                            onClick={() => sendCameraCommand('setFps', fps)}
                                        >
                                            {fps} FPS
                                        </button>
                                    ))}
                                </div>
                            )}
                        </div>

                        {/* Exposure & Locks */}
                        {camera.exposureMin < camera.exposureMax && (
                            <div className="adjustment-slider">
                                <div className="adjustment-slider__heading">
                                    <label>Exposure (EV)</label>
                                    <span>{evValue >= 0 ? `+${evValue.toFixed(1)}` : evValue.toFixed(1)}</span>
                                </div>
                                <input
                                    type="range"
                                    min={camera.exposureMin}
                                    max={camera.exposureMax}
                                    step={1}
                                    value={camera.exposureIndex}
                                    disabled={!controlReady}
                                    onChange={e => sendCameraCommand('setExposure', Number(e.target.value))}
                                />
                            </div>
                        )}

                        {/* White Balance */}
                        <div className="remote-group">
                            <span className="eyebrow">WHITE BALANCE</span>
                            <div className="chip-row chip-row--wrap">
                                {camera.supportedWhiteBalance.map(wb => (
                                    <button
                                        key={wb}
                                        className={`chip ${camera.whiteBalance === wb ? 'chip--active' : ''}`}
                                        disabled={!controlReady}
                                        onClick={() => sendCameraCommand('setWhiteBalance', wb)}
                                    >
                                        {WB_LABELS[wb] ?? wb}
                                    </button>
                                ))}
                            </div>
                        </div>

                        {/* Pro toggles */}
                        <div className="remote-group">
                            <span className="eyebrow">CHURCH PRO CONTROLS</span>
                            <div className="chip-row chip-row--wrap">
                                <button
                                    className={`chip ${camera.aeLock ? 'chip--active' : ''}`}
                                    disabled={!controlReady}
                                    onClick={() => sendCameraCommand('setAeLock', !camera.aeLock)}
                                >
                                    AE Lock
                                </button>
                                <button
                                    className={`chip ${camera.awbLock ? 'chip--active' : ''}`}
                                    disabled={!controlReady}
                                    onClick={() => sendCameraCommand('setAwbLock', !camera.awbLock)}
                                >
                                    WB Lock
                                </button>
                                {camera.stabilizationSupported && (
                                    <button
                                        className={`chip ${camera.stabilization ? 'chip--active' : ''}`}
                                        disabled={!controlReady}
                                        onClick={() => sendCameraCommand('setStabilization', !camera.stabilization)}
                                    >
                                        EIS
                                    </button>
                                )}
                                <button
                                    className={`chip ${camera.lowLight ? 'chip--active' : ''}`}
                                    disabled={!controlReady}
                                    onClick={() => sendCameraCommand('setLowLight', !camera.lowLight)}
                                >
                                    Low-Light
                                </button>
                            </div>
                        </div>

                        {/* Orientation Lock */}
                        <div className="remote-group">
                            <span className="eyebrow">ORIENTATION LOCK</span>
                            <div className="chip-row">
                                {['auto', 'landscape', 'portrait'].map(mode => (
                                    <button
                                        key={mode}
                                        className={`chip ${camera.orientationLock === mode ? 'chip--active' : ''}`}
                                        disabled={!controlReady}
                                        onClick={() => sendCameraCommand('setOrientationLock', mode)}
                                    >
                                        {mode.charAt(0).toUpperCase() + mode.slice(1)}
                                    </button>
                                ))}
                            </div>
                        </div>
                    </section>

                    {/* COLOR & PREVIEW ADJUST */}
                    <section className="panel adjustment-panel">
                        <div className="panel-heading">
                            <div>
                                <span className="eyebrow">COLOR & MONITOR</span>
                                <h2>Video adjust</h2>
                            </div>
                            <span className="heading-icon">☷</span>
                        </div>

                        <AdjustmentSlider label="Brightness" value={brightness} min={50} max={150} onChange={setBrightness} />
                        <AdjustmentSlider label="Contrast" value={contrast} min={50} max={150} onChange={setContrast} />
                        <AdjustmentSlider label="Saturation" value={saturation} min={0} max={200} onChange={setSaturation} />

                        <div className="adjustment-slider">
                            <div className="adjustment-slider__heading">
                                <label>Digital Crop</label>
                                <span>{previewZoom.toFixed(1)}×</span>
                            </div>
                            <input
                                type="range"
                                min={1}
                                max={2}
                                step={0.05}
                                value={previewZoom}
                                onChange={e => setPreviewZoom(Number(e.target.value))}
                            />
                        </div>

                        <button className="text-button adjustment-reset" onClick={resetAdjustments}>
                            Reset adjustments
                        </button>

                        {/* STREAM CHURCH LOGO SETTINGS */}
                        <div className="remote-group" style={{ marginTop: 14, paddingTop: 12, borderTop: '1px solid var(--border)' }}>
                            <span className="eyebrow">CHURCH STREAM LOGO</span>
                            <div className="chip-row">
                                {([
                                    ['bottom-right', 'Bottom-R'],
                                    ['top-right', 'Top-R'],
                                    ['bottom-left', 'Bottom-L'],
                                    ['top-left', 'Top-L'],
                                ] as [LogoPosition, string][]).map(([pos, label]) => (
                                    <button
                                        key={pos}
                                        className={`chip ${logoConfig.position === pos ? 'chip--active' : ''}`}
                                        onClick={() => setLogoConfig(prev => ({ ...prev, position: pos }))}
                                    >
                                        {label}
                                    </button>
                                ))}
                            </div>

                            <div className="chip-row">
                                {([
                                    ['sm', 'Minimal'],
                                    ['md', 'Medium'],
                                    ['lg', 'Large'],
                                ] as [LogoSize, string][]).map(([sz, label]) => (
                                    <button
                                        key={sz}
                                        className={`chip ${logoConfig.size === sz ? 'chip--active' : ''}`}
                                        onClick={() => setLogoConfig(prev => ({ ...prev, size: sz }))}
                                    >
                                        {label}
                                    </button>
                                ))}
                            </div>

                            <div className="adjustment-slider" style={{ marginTop: 4 }}>
                                <div className="adjustment-slider__heading">
                                    <label>Logo Opacity</label>
                                    <span>{Math.round(logoConfig.opacity * 100)}%</span>
                                </div>
                                <input
                                    type="range"
                                    min={30}
                                    max={100}
                                    step={5}
                                    value={Math.round(logoConfig.opacity * 100)}
                                    onChange={e =>
                                        setLogoConfig(prev => ({
                                            ...prev,
                                            opacity: Number(e.target.value) / 100,
                                        }))
                                    }
                                />
                            </div>

                            <div className="output-item" style={{ marginTop: 4 }}>
                                <div>
                                    <strong>Light backdrop pill</strong>
                                    <small>Readable on dark stages</small>
                                </div>
                                <Toggle
                                    checked={logoConfig.backdrop}
                                    onChange={backdrop => setLogoConfig(prev => ({ ...prev, backdrop }))}
                                />
                            </div>
                        </div>
                    </section>

                    {/* OBS & OUTPUT SETTINGS */}
                    <section className="panel output-panel">
                        <div className="panel-heading">
                            <div>
                                <span className="eyebrow">OBS STUDIO INTEGRATION</span>
                                <h2>OBS & Virtual Cam</h2>
                            </div>
                            <button
                                className="text-button"
                                onClick={() => setShowObsGuide(true)}
                            >
                                Setup guide
                            </button>
                        </div>

                        {/* Method 1: Native Virtual Camera (DroidCam-style V4L2 on Linux) */}
                        <div className="obs-method">
                            <div className="output-item">
                                <div>
                                    <strong>Virtual Webcam</strong>
                                    <small>
                                        {vcamStatus?.running
                                            ? `Active on ${vcamStatus.activeDevice}`
                                            : vcamStatus?.devices?.length
                                              ? `Ready (${vcamStatus.devices[0].label})`
                                              : vcamStatus?.platform === 'linux'
                                                ? 'Needs v4l2loopback device'
                                                : 'Use Browser / Media Source'}
                                    </small>
                                </div>
                                <span
                                    className={`output-status ${vcamStatus?.running ? '' : 'output-status--muted'}`}
                                >
                                    {vcamStatus?.running ? 'ON' : 'OFF'}
                                </span>
                            </div>

                            {vcamStatus?.platform === 'linux' && (
                                <div className="output-address__actions">
                                    <button
                                        className={`button ${vcamStatus.running ? 'button--danger' : 'button--gold'}`}
                                        disabled={!vcamStatus.running && vcamStatus.devices.length === 0}
                                        onClick={async () => {
                                            if (vcamStatus.running) {
                                                const next = await window.mahanaim.stopVirtualCamera();
                                                setVcamStatus(next);
                                                showToast('Virtual Camera stopped');
                                            } else {
                                                const next = await window.mahanaim.startVirtualCamera();
                                                setVcamStatus(next);
                                                showToast(
                                                    next.running
                                                        ? `Virtual Camera live on ${next.activeDevice}`
                                                        : next.error ?? 'Unable to start Virtual Camera'
                                                );
                                            }
                                        }}
                                    >
                                        {vcamStatus.running ? 'Stop Virtual Cam' : 'Start Virtual Cam'}
                                    </button>
                                    <button
                                        className="button button--secondary"
                                        onClick={async () => {
                                            const next = await window.mahanaim.getVirtualCameraStatus();
                                            setVcamStatus(next);
                                            showToast(
                                                next.devices.length > 0
                                                    ? `Found ${next.devices[0].path}`
                                                    : 'No v4l2loopback device found'
                                            );
                                        }}
                                    >
                                        ↻ Detect
                                    </button>
                                </div>
                            )}

                            {vcamStatus?.platform === 'linux' && vcamStatus.devices.length === 0 && (
                                <div className="vcam-setup-hint">
                                    <small>Run once in terminal to add a &quot;MAHANAIM CAM&quot; webcam:</small>
                                    <code
                                        onClick={() =>
                                            copyText(vcamStatus.setupCommand, () =>
                                                showToast('Copied v4l2loopback command')
                                            )
                                        }
                                        title="Click to copy command"
                                    >
                                        {vcamStatus.setupCommand}
                                    </code>
                                </div>
                            )}

                            {vcamStatus?.error && <div className="vcam-error">{vcamStatus.error}</div>}
                        </div>

                        {/* Method 2: OBS Browser Source (WebRTC + Auto-Tally) */}
                        <div className="output-address">
                            <div className="output-item" style={{ marginBottom: 6 }}>
                                <span className="eyebrow">OBS BROWSER SOURCE (WEBRTC + AUTO-TALLY)</span>
                                <span className="output-status">{obsViewerCount > 0 ? `${obsViewerCount} LIVE` : 'READY'}</span>
                            </div>
                            <code>{obsUrl}</code>
                            <div className="output-address__actions">
                                <button
                                    className="button button--secondary"
                                    onClick={() => copyText(obsUrl, () => {
                                        setObsCopied(true);
                                        window.setTimeout(() => setObsCopied(false), 2000);
                                    })}
                                >
                                    {obsCopied ? '✓ Copied' : 'Copy Browser URL'}
                                </button>
                                <button
                                    className="button button--secondary"
                                    onClick={() => void window.mahanaim?.openProjectorWindow?.()}
                                >
                                    Open Projector
                                </button>
                            </div>
                        </div>

                        {/* Method 3: DroidCam-style HTTP MJPEG Stream (OBS Media Source) */}
                        <div className="output-address">
                            <div className="output-item" style={{ marginBottom: 6 }}>
                                <span className="eyebrow">OBS MEDIA SOURCE (HTTP VIDEO FEED)</span>
                                <span
                                    className={`output-status ${mjpegClientCount > 0 ? '' : 'output-status--muted'}`}
                                >
                                    {mjpegClientCount > 0 ? `${mjpegClientCount} LIVE` : 'READY'}
                                </span>
                            </div>
                            <code>{mjpegUrl}</code>
                            <button
                                className="button button--secondary button--full"
                                style={{ marginTop: 8 }}
                                onClick={() => copyText(mjpegUrl, () => {
                                    setMjpegCopied(true);
                                    window.setTimeout(() => setMjpegCopied(false), 2000);
                                })}
                            >
                                {mjpegCopied ? '✓ Copied' : 'Copy Media Source URL'}
                            </button>
                        </div>

                        <div className="output-item">
                            <div>
                                <strong>Show stream stats</strong>
                                <small>Monitor overlay</small>
                            </div>
                            <Toggle checked={showStats} onChange={setShowStats} />
                        </div>
                    </section>

                    {/* SESSION */}
                    <section className="panel session-panel">
                        <div className="eyebrow">SESSION</div>
                        <div className="session-state">
                            <span className={isStreaming ? 'session-dot session-dot--active' : 'session-dot'} />
                            {isStreaming ? 'Phone connected' : 'No active session'}
                        </div>

                        {isStreaming && (
                            <button
                                className="button button--danger button--full"
                                onClick={() => {
                                    const sessionId = sessionIdRef.current;
                                    if (sessionId) {
                                        void window.mahanaim.sendSignalingMessage({
                                            type: 'SESSION_END',
                                            sessionId,
                                        });
                                    }
                                    closeWebRTC();
                                    setPairedDevice('');
                                    setOnAir(false);
                                    setAppState(prev => ({ ...prev, connectedDevices: 0 }));
                                    setStreamStatus('Session ended');
                                }}
                            >
                                Disconnect device
                            </button>
                        )}
                    </section>
                </aside>
            </main>

            {/* BOTTOM STATUS BAR */}
            <StatusBar
                signalingPort={appState.signalingPort}
                obsSourcePort={appState.obsSourcePort}
                signalingRunning={appState.signalingRunning}
                connectedDevices={appState.connectedDevices}
            />

            {/* OBS STUDIO SETUP GUIDE MODAL */}
            {showObsGuide && (
                <div className="modal-backdrop" onClick={() => setShowObsGuide(false)}>
                    <div className="modal-card" onClick={e => e.stopPropagation()}>
                        <div className="panel-heading">
                            <div>
                                <span className="eyebrow">OBS STUDIO INTEGRATION</span>
                                <h2>Add MAHANAIM CAM to OBS Studio</h2>
                            </div>
                            <button className="icon-button" onClick={() => setShowObsGuide(false)}>
                                ✕
                            </button>
                        </div>

                        <div className="guide-step">
                            <strong>Option 1 — Browser Source (Recommended · Lowest Latency + Auto-Tally)</strong>
                            <p>
                                In OBS Studio, click <b>+</b> → <b>Browser</b> → paste{' '}
                                <code>{obsUrl}</code>, set Width <b>1920</b> × Height <b>1080</b>.
                                When OBS switches to this scene, your phone&apos;s red <b>ON AIR</b> tally lights up automatically.
                            </p>
                        </div>

                        <div className="guide-step">
                            <strong>Option 2 — Media Source (DroidCam-style HTTP Video Feed)</strong>
                            <p>
                                In OBS Studio, click <b>+</b> → <b>Media Source</b> → uncheck{' '}
                                <b>Local File</b> → set Input to <code>{mjpegUrl}</code>.
                                Works on Windows, Linux, and macOS with zero plugins.
                            </p>
                        </div>

                        <div className="guide-step">
                            <strong>Option 3 — Native Virtual Webcam (Linux V4L2)</strong>
                            <p>
                                Run <code>{vcamStatus?.setupCommand ?? 'sudo modprobe v4l2loopback devices=1 exclusive_caps=1 card_label="MAHANAIM CAM"'}</code> once,
                                click <b>Start Virtual Cam</b> in Studio, then in OBS add{' '}
                                <b>Video Capture Device (V4L2)</b> and pick <b>MAHANAIM CAM</b> (also works in Zoom, Meet, and Teams).
                            </p>
                        </div>

                        <button
                            className="button button--gold button--full"
                            onClick={() => setShowObsGuide(false)}
                        >
                            Got it
                        </button>
                    </div>
                </div>
            )}
        </div>
    );
}

// --------------------------------------------------
// ADJUSTMENT SLIDER
// --------------------------------------------------

function AdjustmentSlider({
    label,
    value,
    min,
    max,
    onChange,
}: {
    label: string;
    value: number;
    min: number;
    max: number;
    onChange: (value: number) => void;
}) {
    return (
        <div className="adjustment-slider">
            <div className="adjustment-slider__heading">
                <label>{label}</label>
                <span>{value}%</span>
            </div>
            <input
                type="range"
                min={min}
                max={max}
                value={value}
                onChange={event => onChange(Number(event.target.value))}
            />
        </div>
    );
}

// --------------------------------------------------
// TOGGLE
// --------------------------------------------------

function Toggle({
    checked,
    onChange,
}: {
    checked: boolean;
    onChange: (value: boolean) => void;
}) {
    return (
        <button
            type="button"
            role="switch"
            aria-checked={checked}
            className={`toggle ${checked ? 'toggle--active' : ''}`}
            onClick={() => onChange(!checked)}
        >
            <span />
        </button>
    );
}
