import * as fs from 'fs';
import * as http from 'http';
import * as path from 'path';
import { WebSocketServer, WebSocket } from 'ws';

export interface ObsSignalMessage {
    viewerId: string;
    type:
        | 'VIEWER_JOINED'
        | 'VIEWER_LEFT'
        | 'SDP_OFFER'
        | 'SDP_ANSWER'
        | 'ICE_CANDIDATE'
        | 'STYLE_UPDATE'
        | 'LOGO_UPDATE'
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

const OBS_SOURCE_HTML = `<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="UTF-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1.0" />
  <title>MAHANAIM CAM — OBS Source</title>
  <style>
    * { margin: 0; padding: 0; box-sizing: border-box; }
    html, body {
      width: 100%; height: 100%;
      background: transparent;
      overflow: hidden;
      font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif;
    }
    #video-container {
      position: fixed;
      inset: 0;
      display: none;
      align-items: center;
      justify-content: center;
      background: #000;
    }
    #remote-video {
      width: 100%;
      height: 100%;
      object-fit: contain;
      background: #000;
    }
    #church-logo-bug {
      position: fixed;
      z-index: 10;
      right: 2%;
      bottom: 2.5%;
      width: 11%;
      min-width: 96px;
      max-width: 320px;
      padding: 6px 10px;
      border-radius: 10px;
      background: rgba(255, 255, 255, 0.88);
      backdrop-filter: blur(8px);
      box-shadow: 0 4px 16px rgba(0, 0, 0, 0.35);
      opacity: 0.92;
      pointer-events: none;
      display: flex;
      align-items: center;
      justify-content: center;
    }
    #church-logo-bug.no-backdrop {
      background: transparent;
      backdrop-filter: none;
      box-shadow: none;
      padding: 0;
    }
    #church-logo-bug img {
      width: 100%;
      height: auto;
      display: block;
    }
    #standby {
      position: fixed;
      inset: 0;
      display: flex;
      flex-direction: column;
      align-items: center;
      justify-content: center;
      background: radial-gradient(circle at 50% 35%, #162235, #0b0f19 72%);
      color: #8b93a8;
      text-align: center;
      gap: 14px;
    }
    .standby-logo {
      background: rgba(255, 255, 255, 0.92);
      padding: 12px 20px;
      border-radius: 14px;
      box-shadow: 0 10px 28px rgba(0, 0, 0, 0.4);
    }
    .standby-logo img {
      width: 180px;
      height: auto;
      display: block;
    }
    .subtitle { font-size: 13px; color: #8fa0b5; }
  </style>
</head>
<body>
  <div id="video-container">
    <video id="remote-video" autoplay playsinline muted></video>
    <div id="church-logo-bug">
      <img src="/church-logo.png" alt="Mahanaim Gospel Ministries" />
    </div>
  </div>
  <div id="standby">
    <div class="standby-logo">
      <img src="/church-logo.png" alt="Mahanaim Gospel Ministries" />
    </div>
    <div class="subtitle" id="status-text">Waiting for camera stream…</div>
  </div>
  <script>
    (function () {
      const params = new URLSearchParams(location.search);
      const video = document.getElementById('remote-video');
      const container = document.getElementById('video-container');
      const standby = document.getElementById('standby');
      const statusText = document.getElementById('status-text');
      const logoBug = document.getElementById('church-logo-bug');

      const transparentStandby = params.get('bg') === 'transparent' || params.get('standby') === '0';
      if (params.get('fit') === 'cover') {
        video.style.objectFit = 'cover';
      }
      if (transparentStandby) {
        standby.style.display = 'none';
      }

      const SIZE_MAP = { sm: '11%', md: '15%', lg: '20%' };

      function applyLogoConfig(cfg) {
        if (!logoBug || !cfg) return;
        const pos = cfg.position || 'bottom-right';
        logoBug.style.top = pos.startsWith('top') ? '2.5%' : 'auto';
        logoBug.style.bottom = pos.startsWith('bottom') ? '2.5%' : 'auto';
        logoBug.style.left = pos.endsWith('left') ? '2%' : 'auto';
        logoBug.style.right = pos.endsWith('right') ? '2%' : 'auto';
        logoBug.style.width = SIZE_MAP[cfg.size] || '11%';
        logoBug.style.opacity = String(typeof cfg.opacity === 'number' ? cfg.opacity : 0.92);
        if (cfg.backdrop === false) {
          logoBug.classList.add('no-backdrop');
        } else {
          logoBug.classList.remove('no-backdrop');
        }
      }

      let ws = null;
      let pc = null;
      let reconnectTimer = null;

      function showStandby(text) {
        container.style.display = 'none';
        if (!transparentStandby) {
          standby.style.display = 'flex';
          statusText.textContent = text;
        }
        if (video.srcObject) video.srcObject = null;
      }

      function showVideo(stream) {
        video.srcObject = stream;
        video.play().catch(function () {});
        standby.style.display = 'none';
        container.style.display = 'flex';
      }

      function closePeer() {
        if (pc) {
          pc.ontrack = null;
          pc.onicecandidate = null;
          pc.onconnectionstatechange = null;
          pc.close();
          pc = null;
        }
      }

      function send(payload) {
        if (ws && ws.readyState === WebSocket.OPEN) {
          ws.send(JSON.stringify(payload));
        }
      }

      function bindObsStudioTally() {
        window.addEventListener('obsSourceActiveChanged', function (event) {
          send({ type: 'OBS_TALLY', active: Boolean(event && event.detail && event.detail.active) });
        });
        window.addEventListener('obsSourceVisibleChanged', function (event) {
          send({ type: 'OBS_TALLY', active: Boolean(event && event.detail && event.detail.visible) });
        });
      }

      async function handleOffer(sdp) {
        closePeer();
        pc = new RTCPeerConnection({ iceServers: [] });

        pc.ontrack = function (event) {
          const stream = event.streams[0] || new MediaStream([event.track]);
          showVideo(stream);
        };

        pc.onicecandidate = function (event) {
          if (!event.candidate) return;
          send({
            type: 'ICE_CANDIDATE',
            candidate: event.candidate.candidate,
            sdpMid: event.candidate.sdpMid,
            sdpMLineIndex: event.candidate.sdpMLineIndex
          });
        };

        pc.onconnectionstatechange = function () {
          if (!pc) return;
          if (pc.connectionState === 'disconnected' || pc.connectionState === 'failed' || pc.connectionState === 'closed') {
            showStandby('Waiting for camera stream…');
          }
        };

        await pc.setRemoteDescription({ type: 'offer', sdp: sdp });
        const answer = await pc.createAnswer();
        await pc.setLocalDescription(answer);
        send({ type: 'SDP_ANSWER', sdp: answer.sdp });
      }

      function connect() {
        clearTimeout(reconnectTimer);
        const protocol = location.protocol === 'https:' ? 'wss:' : 'ws:';
        ws = new WebSocket(protocol + '//' + location.host + '/ws');

        ws.onopen = function () {
          statusText.textContent = 'Connected to Studio — waiting for phone…';
          if (typeof window.obsstudio !== 'undefined') {
            send({ type: 'OBS_TALLY', active: true });
          }
        };

        ws.onmessage = async function (event) {
          try {
            const msg = JSON.parse(event.data);
            if (msg.type === 'SDP_OFFER' && msg.sdp) {
              await handleOffer(msg.sdp);
            } else if (msg.type === 'ICE_CANDIDATE' && pc && msg.candidate) {
              await pc.addIceCandidate({
                candidate: msg.candidate,
                sdpMid: msg.sdpMid,
                sdpMLineIndex: msg.sdpMLineIndex
              });
            } else if (msg.type === 'STYLE_UPDATE') {
              if (typeof msg.filter === 'string') video.style.filter = msg.filter;
              if (typeof msg.transform === 'string') video.style.transform = msg.transform;
            } else if (msg.type === 'LOGO_UPDATE') {
              applyLogoConfig(msg);
            } else if (msg.type === 'STREAM_STOPPED') {
              closePeer();
              showStandby('Waiting for camera stream…');
            }
          } catch (err) {
            console.warn('[OBS Source] Message error:', err);
          }
        };

        ws.onclose = function () {
          closePeer();
          showStandby('Reconnecting to MAHANAIM CAM Studio…');
          reconnectTimer = setTimeout(connect, 2000);
        };
      }

      bindObsStudioTally();
      connect();
    })();
  </script>
</body>
</html>`;

function loadChurchLogo(): Buffer | null {
    const candidates = [
        path.resolve(__dirname, '../../resources/church-logo.png'),
        path.resolve(__dirname, '../../../resources/church-logo.png'),
        path.resolve(process.cwd(), 'resources/church-logo.png'),
        path.resolve(process.cwd(), 'apps/windows-studio/resources/church-logo.png'),
    ];
    for (const candidate of candidates) {
        try {
            if (fs.existsSync(candidate)) {
                return fs.readFileSync(candidate);
            }
        } catch {
            // Try next candidate path.
        }
    }
    return null;
}

/**
 * Local HTTP + WebSocket server that powers OBS Studio integration:
 *  - GET /                -> Live WebRTC OBS Browser Source (with Auto-Tally + minimal church logo)
 *  - GET /church-logo.png -> Mahanaim Gospel Ministries stream logo
 *  - GET /video           -> DroidCam-compatible HTTP MJPEG stream (with church logo baked in)
 *  - GET /mjpeg           -> Alias for /video
 *  - GET /snapshot.jpg    -> Latest JPEG still frame
 *  - WS  /ws              -> Local WebRTC signaling between Desktop Studio and OBS viewers
 */
export class ObsSourceServer {
    private _server: http.Server | null = null;
    private _wss: WebSocketServer | null = null;
    private _port: number;
    private _viewerCounter = 0;
    private readonly _viewers = new Map<string, WebSocket>();
    private readonly _mjpegClients = new Set<http.ServerResponse>();
    private _latestJpeg: Buffer | null = null;
    private _churchLogoPng: Buffer | null = null;
    private _lastLogoConfig: Record<string, unknown> | null = null;
    private _onSignal: ((message: ObsSignalMessage) => void) | null = null;

    constructor(port: number) {
        this._port = port;
        this._churchLogoPng = loadChurchLogo();
    }

    setSignalHandler(handler: (message: ObsSignalMessage) => void): void {
        this._onSignal = handler;
    }

    sendToViewer(viewerId: string, payload: Record<string, unknown>): boolean {
        const socket = this._viewers.get(viewerId);
        if (!socket || socket.readyState !== WebSocket.OPEN) return false;
        socket.send(JSON.stringify(payload));
        return true;
    }

    broadcast(payload: Record<string, unknown>): void {
        if (payload.type === 'LOGO_UPDATE') {
            this._lastLogoConfig = payload;
        }
        const serialized = JSON.stringify(payload);
        for (const socket of this._viewers.values()) {
            if (socket.readyState === WebSocket.OPEN) {
                socket.send(serialized);
            }
        }
    }

    /** Push a new JPEG frame to all connected HTTP MJPEG (/video) clients. */
    pushJpegFrame(frame: Buffer): void {
        this._latestJpeg = frame;
        if (this._mjpegClients.size === 0) return;

        const header = Buffer.from(
            `--mahanaimframe\r\nContent-Type: image/jpeg\r\nContent-Length: ${frame.length}\r\n\r\n`
        );
        const footer = Buffer.from('\r\n');

        for (const res of [...this._mjpegClients]) {
            if (res.destroyed || res.writableEnded) {
                this._mjpegClients.delete(res);
                this.notifyMjpegCount();
                continue;
            }
            if (res.writableLength > 512 * 1024) continue;
            try {
                res.write(header);
                res.write(frame);
                res.write(footer);
            } catch {
                this._mjpegClients.delete(res);
                this.notifyMjpegCount();
            }
        }
    }

    get port(): number {
        return this._port;
    }

    getViewerIds(): string[] {
        return [...this._viewers.keys()];
    }

    getMjpegClientCount(): number {
        return this._mjpegClients.size;
    }

    private notifyMjpegCount(): void {
        this._onSignal?.({
            viewerId: 'mjpeg',
            type: 'MJPEG_CLIENTS_CHANGED',
            mjpegClientCount: this._mjpegClients.size,
        });
    }

    start(maxPortAttempts = 20): Promise<void> {
        return this.listenWithFallback(this._port, maxPortAttempts);
    }

    private listenWithFallback(port: number, remainingAttempts: number): Promise<void> {
        return new Promise((resolve, reject) => {
            const server = http.createServer((req, res) => {
                const pathname = (req.url ?? '/').split('?')[0];

                if (pathname === '/church-logo.png') {
                    if (!this._churchLogoPng) {
                        this._churchLogoPng = loadChurchLogo();
                    }
                    if (!this._churchLogoPng) {
                        res.writeHead(404, { 'Content-Type': 'text/plain' });
                        res.end('Logo not found');
                        return;
                    }
                    res.writeHead(200, {
                        'Content-Type': 'image/png',
                        'Content-Length': this._churchLogoPng.length,
                        'Cache-Control': 'public, max-age=3600',
                        'Access-Control-Allow-Origin': '*',
                    });
                    res.end(this._churchLogoPng);
                    return;
                }

                if (pathname === '/video' || pathname === '/mjpeg') {
                    res.writeHead(200, {
                        'Content-Type': 'multipart/x-mixed-replace; boundary=mahanaimframe',
                        'Cache-Control': 'no-store, no-cache, must-revalidate',
                        Pragma: 'no-cache',
                        Connection: 'close',
                        'Access-Control-Allow-Origin': '*',
                    });
                    this._mjpegClients.add(res);
                    this.notifyMjpegCount();

                    if (this._latestJpeg) {
                        const header = Buffer.from(
                            `--mahanaimframe\r\nContent-Type: image/jpeg\r\nContent-Length: ${this._latestJpeg.length}\r\n\r\n`
                        );
                        res.write(header);
                        res.write(this._latestJpeg);
                        res.write('\r\n');
                    }

                    req.on('close', () => {
                        this._mjpegClients.delete(res);
                        this.notifyMjpegCount();
                    });
                    return;
                }

                if (pathname === '/snapshot.jpg') {
                    if (!this._latestJpeg) {
                        res.writeHead(503, { 'Content-Type': 'text/plain' });
                        res.end('No frame available yet');
                        return;
                    }
                    res.writeHead(200, {
                        'Content-Type': 'image/jpeg',
                        'Content-Length': this._latestJpeg.length,
                        'Cache-Control': 'no-cache',
                        'Access-Control-Allow-Origin': '*',
                    });
                    res.end(this._latestJpeg);
                    return;
                }

                res.writeHead(200, {
                    'Content-Type': 'text/html; charset=utf-8',
                    'Cache-Control': 'no-cache',
                    'Access-Control-Allow-Origin': '*',
                });
                res.end(OBS_SOURCE_HTML);
            });

            server.once('error', (err: NodeJS.ErrnoException) => {
                if (
                    (err.code === 'EADDRINUSE' || err.code === 'EACCES') &&
                    remainingAttempts > 1
                ) {
                    console.warn(`[ObsSourceServer] Port ${port} unavailable (${err.code}), trying ${port + 1}...`);
                    resolve(this.listenWithFallback(port + 1, remainingAttempts - 1));
                    return;
                }
                console.error('[ObsSourceServer] Error:', err.message);
                reject(err);
            });

            server.listen(port, '0.0.0.0', () => {
                this._port = port;
                this._server = server;

                // Attach WebSocketServer ONLY after HTTP bind succeeds so bind errors
                // are never re-emitted as uncaught exceptions on the WebSocketServer.
                const wss = new WebSocketServer({ server, path: '/ws' });
                this._wss = wss;

                wss.on('error', (err: Error) => {
                    console.error('[ObsSourceServer] WebSocket server error:', err.message);
                });

                wss.on('connection', (ws: WebSocket) => {
                    this._viewerCounter += 1;
                    const viewerId = `obs-${this._viewerCounter}`;
                    this._viewers.set(viewerId, ws);

                    console.log(`[ObsSourceServer] Viewer connected: ${viewerId} (total=${this._viewers.size})`);
                    if (this._lastLogoConfig) {
                        ws.send(JSON.stringify(this._lastLogoConfig));
                    }
                    this._onSignal?.({ viewerId, type: 'VIEWER_JOINED' });

                    ws.on('message', (data: Buffer) => {
                        try {
                            const parsed = JSON.parse(data.toString('utf8')) as Record<string, unknown>;
                            const type = parsed.type;
                            if (type === 'SDP_ANSWER' && typeof parsed.sdp === 'string') {
                                this._onSignal?.({ viewerId, type: 'SDP_ANSWER', sdp: parsed.sdp });
                            } else if (type === 'ICE_CANDIDATE' && typeof parsed.candidate === 'string') {
                                this._onSignal?.({
                                    viewerId,
                                    type: 'ICE_CANDIDATE',
                                    candidate: parsed.candidate,
                                    sdpMid: typeof parsed.sdpMid === 'string' ? parsed.sdpMid : null,
                                    sdpMLineIndex: typeof parsed.sdpMLineIndex === 'number' ? parsed.sdpMLineIndex : null,
                                });
                            } else if (type === 'OBS_TALLY') {
                                this._onSignal?.({
                                    viewerId,
                                    type: 'OBS_TALLY',
                                    active: Boolean(parsed.active),
                                });
                            }
                        } catch {
                            // Ignore malformed viewer frames.
                        }
                    });

                    ws.on('close', () => {
                        this._viewers.delete(viewerId);
                        console.log(`[ObsSourceServer] Viewer disconnected: ${viewerId} (total=${this._viewers.size})`);
                        this._onSignal?.({ viewerId, type: 'VIEWER_LEFT' });
                    });
                });

                console.log(`[ObsSourceServer] Serving OBS source at http://localhost:${this._port} (MJPEG: /video)`);
                resolve();
            });
        });
    }

    stop(): Promise<void> {
        return new Promise(resolve => {
            for (const res of this._mjpegClients) {
                try {
                    res.end();
                } catch {
                    // Ignore close errors.
                }
            }
            this._mjpegClients.clear();

            for (const socket of this._viewers.values()) {
                socket.close(1000, 'Server shutting down');
            }
            this._viewers.clear();
            this._wss?.close();
            this._wss = null;

            if (!this._server) {
                resolve();
                return;
            }
            this._server.close(() => {
                console.log('[ObsSourceServer] Stopped');
                this._server = null;
                resolve();
            });
        });
    }
}
