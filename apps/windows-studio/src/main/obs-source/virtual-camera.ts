import { spawn, spawnSync, type ChildProcessWithoutNullStreams } from 'node:child_process';
import * as fs from 'node:fs';
import * as path from 'node:path';

export interface VirtualCameraDevice {
    path: string;
    label: string;
}

export interface VirtualCameraStatus {
    platform: NodeJS.Platform;
    ffmpegAvailable: boolean;
    devices: VirtualCameraDevice[];
    activeDevice: string | null;
    running: boolean;
    error: string | null;
    setupCommand: string;
}

const LOOPBACK_PATTERN = /mahanaim|loopback|dummy|virtual|droidcam|obs/i;
const LINUX_SETUP_COMMAND =
    'sudo modprobe v4l2loopback devices=1 exclusive_caps=1 card_label="MAHANAIM CAM"';

export class VirtualCameraManager {
    private _proc: ChildProcessWithoutNullStreams | null = null;
    private _activeDevice: string | null = null;
    private _error: string | null = null;
    private _ffmpegAvailable: boolean | null = null;
    private _onStatusChange: ((status: VirtualCameraStatus) => void) | null = null;

    setStatusHandler(handler: (status: VirtualCameraStatus) => void): void {
        this._onStatusChange = handler;
    }

    private checkFfmpeg(): boolean {
        if (this._ffmpegAvailable !== null) return this._ffmpegAvailable;
        const result = spawnSync('ffmpeg', ['-version'], { stdio: 'ignore' });
        this._ffmpegAvailable = result.status === 0;
        return this._ffmpegAvailable;
    }

    detectDevices(): VirtualCameraDevice[] {
        if (process.platform !== 'linux') return [];

        const sysDir = '/sys/class/video4linux';
        if (!fs.existsSync(sysDir)) return [];

        const devices: VirtualCameraDevice[] = [];
        try {
            const entries = fs.readdirSync(sysDir).sort();
            for (const entry of entries) {
                const namePath = path.join(sysDir, entry, 'name');
                if (!fs.existsSync(namePath)) continue;
                const label = fs.readFileSync(namePath, 'utf8').trim();
                const devPath = `/dev/${entry}`;
                if (LOOPBACK_PATTERN.test(label) && fs.existsSync(devPath)) {
                    devices.push({ path: devPath, label });
                }
            }
        } catch {
            // Ignore sysfs read issues.
        }
        return devices;
    }

    getStatus(): VirtualCameraStatus {
        const devices = this.detectDevices();
        return {
            platform: process.platform,
            ffmpegAvailable: this.checkFfmpeg(),
            devices,
            activeDevice: this._activeDevice,
            running: this._proc !== null,
            error: this._error,
            setupCommand: LINUX_SETUP_COMMAND,
        };
    }

    start(requestedDevice?: string): VirtualCameraStatus {
        if (this._proc) return this.getStatus();
        this._error = null;

        if (process.platform !== 'linux') {
            this._error = 'Native V4L2 virtual camera is Linux-only. On Windows/macOS, use OBS Browser Source or Media Source (/video).';
            this.emitStatus();
            return this.getStatus();
        }

        if (!this.checkFfmpeg()) {
            this._error = 'ffmpeg not found in PATH. Install ffmpeg to enable Virtual Camera.';
            this.emitStatus();
            return this.getStatus();
        }

        const devices = this.detectDevices();
        const target = requestedDevice
            ? devices.find(d => d.path === requestedDevice)
            : devices[0];

        if (!target) {
            this._error = 'No v4l2loopback virtual camera device detected. Run the setup command below.';
            this.emitStatus();
            return this.getStatus();
        }

        try {
            const proc = spawn('ffmpeg', [
                '-loglevel', 'error',
                '-fflags', 'nobuffer',
                '-flags', 'low_delay',
                '-f', 'image2pipe',
                '-vcodec', 'mjpeg',
                '-i', 'pipe:0',
                '-f', 'v4l2',
                '-vcodec', 'rawvideo',
                '-pix_fmt', 'yuv420p',
                target.path,
            ]);

            this._proc = proc;
            this._activeDevice = target.path;

            let stderrBuf = '';
            proc.stderr.on('data', chunk => {
                stderrBuf += chunk.toString('utf8');
            });

            proc.on('error', err => {
                this._error = `ffmpeg error: ${err.message}`;
                this._proc = null;
                this._activeDevice = null;
                this.emitStatus();
            });

            proc.on('exit', code => {
                if (this._proc === proc) {
                    this._proc = null;
                    this._activeDevice = null;
                    if (code && code !== 0 && !this._error) {
                        this._error = stderrBuf.trim() || `Virtual camera stopped (exit ${code})`;
                    }
                    this.emitStatus();
                }
            });

            console.log(`[VirtualCamera] Streaming to ${target.path} (${target.label})`);
            this.emitStatus();
        } catch (err) {
            this._error = err instanceof Error ? err.message : 'Unable to start virtual camera';
            this._proc = null;
            this._activeDevice = null;
            this.emitStatus();
        }

        return this.getStatus();
    }

    pushJpegFrame(frame: Buffer): void {
        const proc = this._proc;
        if (!proc || proc.killed || proc.stdin.destroyed || !proc.stdin.writable) return;
        // Drop frame if ffmpeg stdin is backpressured to keep latency near zero.
        if (proc.stdin.writableLength > 512 * 1024) return;
        try {
            proc.stdin.write(frame);
        } catch {
            // Ignore transient pipe close.
        }
    }

    stop(): VirtualCameraStatus {
        const proc = this._proc;
        this._proc = null;
        this._activeDevice = null;
        this._error = null;

        if (proc) {
            try {
                proc.stdin.end();
                proc.kill('SIGTERM');
            } catch {
                // Ignore kill errors.
            }
        }
        this.emitStatus();
        return this.getStatus();
    }

    private emitStatus(): void {
        this._onStatusChange?.(this.getStatus());
    }
}
