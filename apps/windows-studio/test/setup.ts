import '@testing-library/jest-dom';
import { vi } from 'vitest';

if (typeof window !== 'undefined' && !window.mahanaim) {
    window.mahanaim = {
        getConnectionInfo: vi.fn().mockResolvedValue({
            signalingPort: 8765,
            obsSourcePort: 8766,
            lanAddresses: ['192.168.1.10'],
            signalingRunning: true,
        }),
        sendSignalingMessage: vi.fn().mockResolvedValue(true),
        onSignalingMessage: vi.fn().mockReturnValue(() => {}),
        getObsViewers: vi.fn().mockResolvedValue([]),
        getObsMjpegCount: vi.fn().mockResolvedValue(0),
        sendObsMessage: vi.fn().mockResolvedValue(true),
        broadcastObsMessage: vi.fn().mockResolvedValue(true),
        pushObsFrame: vi.fn(),
        onObsSignal: vi.fn().mockReturnValue(() => {}),
        getVirtualCameraStatus: vi.fn().mockResolvedValue({
            platform: 'linux',
            ffmpegAvailable: true,
            devices: [],
            activeDevice: null,
            running: false,
            error: null,
            setupCommand: 'sudo modprobe v4l2loopback devices=1 exclusive_caps=1 card_label="MAHANAIM CAM"',
        }),
        startVirtualCamera: vi.fn().mockResolvedValue({
            platform: 'linux',
            ffmpegAvailable: true,
            devices: [],
            activeDevice: null,
            running: false,
            error: null,
            setupCommand: 'sudo modprobe v4l2loopback devices=1 exclusive_caps=1 card_label="MAHANAIM CAM"',
        }),
        stopVirtualCamera: vi.fn().mockResolvedValue({
            platform: 'linux',
            ffmpegAvailable: true,
            devices: [],
            activeDevice: null,
            running: false,
            error: null,
            setupCommand: 'sudo modprobe v4l2loopback devices=1 exclusive_caps=1 card_label="MAHANAIM CAM"',
        }),
        onVirtualCameraStatus: vi.fn().mockReturnValue(() => {}),
        openProjectorWindow: vi.fn().mockResolvedValue(true),
    };
}
