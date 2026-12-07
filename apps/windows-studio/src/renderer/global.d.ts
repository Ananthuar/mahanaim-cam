import type { SignalingMessage } from '@mahanaim-cam/protocol';

declare global {
    interface DesktopConnectionInfo {
        signalingPort: number;
        obsSourcePort: number;
        lanAddresses: string[];
        signalingRunning: boolean;
    }

    interface ObsSignalMessage {
        viewerId: string;
        type:
            | 'VIEWER_JOINED'
            | 'VIEWER_LEFT'
            | 'SDP_OFFER'
            | 'SDP_ANSWER'
            | 'ICE_CANDIDATE'
            | 'STYLE_UPDATE'
            | 'OBS_TALLY'
            | 'MJPEG_CLIENTS_CHANGED';
        sdp?: string;
        candidate?: string;
        sdpMid?: string | null;
        sdpMLineIndex?: number | null;
        filter?: string;
        transform?: string;
        active?: boolean;
        mjpegClientCount?: number;
    }

    interface VirtualCameraDevice {
        path: string;
        label: string;
    }

    interface VirtualCameraStatus {
        platform: string;
        ffmpegAvailable: boolean;
        devices: VirtualCameraDevice[];
        activeDevice: string | null;
        running: boolean;
        error: string | null;
        setupCommand: string;
    }

    interface Window {
        mahanaim: {
            getConnectionInfo: () => Promise<DesktopConnectionInfo>;
            sendSignalingMessage: (message: SignalingMessage) => Promise<boolean>;
            onSignalingMessage: (callback: (message: SignalingMessage) => void) => () => void;
            getObsViewers: () => Promise<string[]>;
            getObsMjpegCount: () => Promise<number>;
            sendObsMessage: (viewerId: string, payload: Record<string, unknown>) => Promise<boolean>;
            broadcastObsMessage: (payload: Record<string, unknown>) => Promise<boolean>;
            pushObsFrame: (frame: Uint8Array) => void;
            onObsSignal: (callback: (message: ObsSignalMessage) => void) => () => void;
            getVirtualCameraStatus: () => Promise<VirtualCameraStatus>;
            startVirtualCamera: (devicePath?: string) => Promise<VirtualCameraStatus>;
            stopVirtualCamera: () => Promise<VirtualCameraStatus>;
            onVirtualCameraStatus: (callback: (status: VirtualCameraStatus) => void) => () => void;
            openProjectorWindow: () => Promise<boolean>;
        };
    }
}

declare module '*.png' {
    const src: string;
    export default src;
}

export {};
