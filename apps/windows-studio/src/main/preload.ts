import { contextBridge, ipcRenderer } from 'electron';

import type { SignalingMessage } from '@mahanaim-cam/protocol';
import type { ObsSignalMessage } from './obs-source/server';
import type { VirtualCameraStatus } from './obs-source/virtual-camera';

export interface DesktopConnectionInfo {
    signalingPort: number;
    obsSourcePort: number;
    lanAddresses: string[];
    signalingRunning: boolean;
}

contextBridge.exposeInMainWorld('mahanaim', {
    getConnectionInfo: (): Promise<DesktopConnectionInfo> => {
        return ipcRenderer.invoke('connection:get-info');
    },

    sendSignalingMessage: (message: SignalingMessage): Promise<boolean> => {
        return ipcRenderer.invoke('signaling:send', message);
    },

    onSignalingMessage: (
        callback: (message: SignalingMessage) => void
    ): (() => void) => {
        const listener = (
            _event: Electron.IpcRendererEvent,
            message: SignalingMessage
        ) => {
            callback(message);
        };

        ipcRenderer.on('signaling:message', listener);
        return () => {
            ipcRenderer.removeListener('signaling:message', listener);
        };
    },

    getObsViewers: (): Promise<string[]> => {
        return ipcRenderer.invoke('obs:get-viewers');
    },

    getObsMjpegCount: (): Promise<number> => {
        return ipcRenderer.invoke('obs:get-mjpeg-count');
    },

    sendObsMessage: (
        viewerId: string,
        payload: Record<string, unknown>
    ): Promise<boolean> => {
        return ipcRenderer.invoke('obs:send', viewerId, payload);
    },

    broadcastObsMessage: (
        payload: Record<string, unknown>
    ): Promise<boolean> => {
        return ipcRenderer.invoke('obs:broadcast', payload);
    },

    pushObsFrame: (frame: Uint8Array): void => {
        ipcRenderer.send('obs:push-frame', frame);
    },

    onObsSignal: (
        callback: (message: ObsSignalMessage) => void
    ): (() => void) => {
        const listener = (
            _event: Electron.IpcRendererEvent,
            message: ObsSignalMessage
        ) => {
            callback(message);
        };

        ipcRenderer.on('obs:signal', listener);
        return () => {
            ipcRenderer.removeListener('obs:signal', listener);
        };
    },

    getVirtualCameraStatus: (): Promise<VirtualCameraStatus> => {
        return ipcRenderer.invoke('vcam:status');
    },

    startVirtualCamera: (devicePath?: string): Promise<VirtualCameraStatus> => {
        return ipcRenderer.invoke('vcam:start', devicePath);
    },

    stopVirtualCamera: (): Promise<VirtualCameraStatus> => {
        return ipcRenderer.invoke('vcam:stop');
    },

    onVirtualCameraStatus: (
        callback: (status: VirtualCameraStatus) => void
    ): (() => void) => {
        const listener = (
            _event: Electron.IpcRendererEvent,
            status: VirtualCameraStatus
        ) => {
            callback(status);
        };

        ipcRenderer.on('vcam:status-changed', listener);
        return () => {
            ipcRenderer.removeListener('vcam:status-changed', listener);
        };
    },

    openProjectorWindow: (): Promise<boolean> => {
        return ipcRenderer.invoke('projector:open');
    },
});
