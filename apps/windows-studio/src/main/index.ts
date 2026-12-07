
import { app, BrowserWindow, shell, ipcMain } from 'electron';
import * as path from 'path';

import {
    SignalingServer,
    getLanIPv4Addresses,
} from './signaling/server';

import { ObsSourceServer } from './obs-source/server';
import { VirtualCameraManager } from './obs-source/virtual-camera';

import type { SignalingMessage } from '@mahanaim-cam/protocol';

// Server configuration (defaults; automatically fall back if port is busy)
const DEFAULT_SIGNALING_PORT = 8765;
const DEFAULT_OBS_SOURCE_PORT = 8766;

const isDev = process.env.NODE_ENV === 'development' || !app.isPackaged;

// Prevent duplicate instances on Windows (which previously caused EADDRINUSE crashes)
const gotSingleInstanceLock = app.requestSingleInstanceLock();
if (!gotSingleInstanceLock) {
    app.quit();
}

// Application references
let mainWindow: BrowserWindow | null = null;
let projectorWindow: BrowserWindow | null = null;

const signalingServer = new SignalingServer(DEFAULT_SIGNALING_PORT);
const obsServer = new ObsSourceServer(DEFAULT_OBS_SOURCE_PORT);
const virtualCamera = new VirtualCameraManager();

app.on('second-instance', () => {
    if (mainWindow && !mainWindow.isDestroyed()) {
        if (mainWindow.isMinimized()) mainWindow.restore();
        mainWindow.focus();
    }
});

// --------------------------------------------------
// ANDROID, OBS & VIRTUAL CAMERA FORWARDING
// --------------------------------------------------

signalingServer.setMessageHandler((message) => {
    if (mainWindow && !mainWindow.isDestroyed()) {
        mainWindow.webContents.send('signaling:message', message);
    }
});

obsServer.setSignalHandler((message) => {
    if (mainWindow && !mainWindow.isDestroyed()) {
        mainWindow.webContents.send('obs:signal', message);
    }
});

virtualCamera.setStatusHandler((status) => {
    if (mainWindow && !mainWindow.isDestroyed()) {
        mainWindow.webContents.send('vcam:status-changed', status);
    }
});

// --------------------------------------------------
// IPC HANDLERS
// --------------------------------------------------

// Get desktop connection information
ipcMain.handle('connection:get-info', () => {
    return {
        signalingPort: signalingServer.port,
        obsSourcePort: obsServer.port,
        lanAddresses: getLanIPv4Addresses(),
        signalingRunning: signalingServer.isRunning,
    };
});

// Send signaling messages from renderer to Android
ipcMain.handle(
    'signaling:send',
    (_event, message: SignalingMessage) => {
        const allowedTypes = [
            'SESSION_START',
            'SESSION_END',
            'SDP_OFFER',
            'ICE_CANDIDATE',
        ];

        if (
            !message ||
            typeof message !== 'object' ||
            !allowedTypes.includes(message.type)
        ) {
            return false;
        }

        return signalingServer.sendToPaired(message);
    },
);

// Relay WebRTC signaling / style messages to OBS browser source viewers
ipcMain.handle('obs:get-viewers', () => {
    return obsServer.getViewerIds();
});

ipcMain.handle(
    'obs:send',
    (_event, viewerId: string, payload: Record<string, unknown>) => {
        if (typeof viewerId !== 'string' || !payload || typeof payload !== 'object') {
            return false;
        }
        return obsServer.sendToViewer(viewerId, payload);
    },
);

ipcMain.handle(
    'obs:broadcast',
    (_event, payload: Record<string, unknown>) => {
        if (!payload || typeof payload !== 'object') return false;
        obsServer.broadcast(payload);
        return true;
    },
);

ipcMain.handle('obs:get-mjpeg-count', () => {
    return obsServer.getMjpegClientCount();
});

// Fire-and-forget JPEG frame relay for HTTP MJPEG (/video) & V4L2 Virtual Camera
ipcMain.on('obs:push-frame', (_event, frame: Uint8Array) => {
    if (!frame || frame.byteLength === 0) return;
    const buffer = Buffer.from(frame.buffer, frame.byteOffset, frame.byteLength);
    obsServer.pushJpegFrame(buffer);
    virtualCamera.pushJpegFrame(buffer);
});

// Virtual Camera (Linux v4l2loopback + ffmpeg) controls
ipcMain.handle('vcam:status', () => {
    return virtualCamera.getStatus();
});

ipcMain.handle('vcam:start', (_event, devicePath?: string) => {
    return virtualCamera.start(typeof devicePath === 'string' ? devicePath : undefined);
});

ipcMain.handle('vcam:stop', () => {
    return virtualCamera.stop();
});

// Open a clean-feed / church projector window showing the OBS source output
ipcMain.handle('projector:open', () => {
    if (projectorWindow && !projectorWindow.isDestroyed()) {
        projectorWindow.focus();
        return true;
    }

    projectorWindow = new BrowserWindow({
        width: 1280,
        height: 720,
        backgroundColor: '#000000',
        autoHideMenuBar: true,
        title: 'MAHANAIM CAM — Clean Feed / Projector',
        webPreferences: {
            contextIsolation: true,
            nodeIntegration: false,
        },
    });

    projectorWindow.loadURL(`http://localhost:${obsServer.port}`);
    projectorWindow.on('closed', () => {
        projectorWindow = null;
    });
    return true;
});

// --------------------------------------------------
// CREATE MAIN WINDOW
// --------------------------------------------------

function createWindow(): void {
    mainWindow = new BrowserWindow({
        width: 1280,
        height: 800,
        minWidth: 900,
        minHeight: 600,
        backgroundColor: '#0d0f14',
        icon: path.join(__dirname, '../../resources/icon.png'),

        titleBarStyle: 'hidden',

        titleBarOverlay: {
            color: '#13161e',
            symbolColor: '#8b93a8',
            height: 52,
        },

        webPreferences: {
            preload: path.join(__dirname, 'preload.js'),
            contextIsolation: true,
            nodeIntegration: false,
            backgroundThrottling: false,
        },

        show: false,
    });

    // Load application
    if (isDev) {
        mainWindow.loadURL('http://localhost:5173');

        mainWindow.webContents.openDevTools({
            mode: 'detach',
        });
    } else {
        mainWindow.loadFile(
            path.join(__dirname, '../renderer/index.html')
        );
    }

    // Show window when ready
    mainWindow.once('ready-to-show', () => {
        mainWindow?.show();
    });

    // Handle external links securely
    mainWindow.webContents.setWindowOpenHandler(({ url }) => {
        shell.openExternal(url);
        return { action: 'deny' };
    });

    // Clear window reference
    mainWindow.on('closed', () => {
        mainWindow = null;
    });
}

// --------------------------------------------------
// APPLICATION STARTUP
// --------------------------------------------------

app.whenReady().then(async () => {
    if (!gotSingleInstanceLock) return;
    console.log('[Main] Electron app ready');

    // Start signaling server
    try {
        await signalingServer.start();

        console.log(
            `[Main] Signaling server started on ws://localhost:${signalingServer.port}`
        );

        const addresses = getLanIPv4Addresses();

        addresses.forEach((address) => {
            console.log(
                `[Main] Android connection: ws://${address}:${signalingServer.port}`
            );
        });
    } catch (err) {
        console.error(
            '[Main] Failed to start signaling server:',
            err
        );
    }

    // Start OBS source server
    try {
        await obsServer.start();

        console.log(
            `[Main] OBS Source server started on http://localhost:${obsServer.port}`
        );
    } catch (err) {
        console.error(
            '[Main] Failed to start OBS source server:',
            err
        );
    }

    // Create application window
    createWindow();

    // macOS window activation support
    app.on('activate', () => {
        if (BrowserWindow.getAllWindows().length === 0) {
            createWindow();
        }
    });
});

// --------------------------------------------------
// APPLICATION SHUTDOWN
// --------------------------------------------------

app.on('window-all-closed', async () => {
    console.log('[Main] All windows closed — shutting down servers');

    virtualCamera.stop();
    await signalingServer.stop();
    await obsServer.stop();

    if (process.platform !== 'darwin') {
        app.quit();
    }
});

// --------------------------------------------------
// SECURITY: NAVIGATION PROTECTION
// --------------------------------------------------

app.on('web-contents-created', (_event, contents) => {
    contents.on('will-navigate', (event, url) => {
        if (
            url.startsWith(`http://localhost:${obsServer.port}`) ||
            (isDev && url.startsWith('http://localhost:5173'))
        ) {
            return;
        }
        event.preventDefault();
    });
});
