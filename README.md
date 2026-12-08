# MAHANAIM CAM

**Free · Open-source · Church-branded smartphone webcam for Mahanaim Gospel Ministries**

Turn your Android phone into a wireless webcam for your desktop. Stream locally using WebRTC with minimal **Mahanaim Gospel Ministries** stream branding — no cloud dependency, subscription, or third-party branding.

> **v1.0.0 Released!** High-quality zero-copy WebRTC streaming, full remote camera controls, OBS Studio integration (Browser Source with Automatic ON AIR Tally, DroidCam-style HTTP `/video` feed, and Linux Virtual Webcam), and ready-to-install Windows & Android packages.

---

## Download & Install (No Coding Required)

Go to the **[v1.0.0 Releases Page](https://github.com/Ananthuar/mahanaim-cam/releases/latest)** or download directly:

- **Windows Laptop (1-Click Installer):** [MAHANAIM-CAM-Setup-1.0.0.exe](https://github.com/Ananthuar/mahanaim-cam/releases/download/v1.0.0/MAHANAIM-CAM-Setup-1.0.0.exe)
- **Windows Laptop (Portable, no install):** [MAHANAIM-CAM-Portable-1.0.0.exe](https://github.com/Ananthuar/mahanaim-cam/releases/download/v1.0.0/MAHANAIM-CAM-Portable-1.0.0.exe)
- **Android Phone:** [MAHANAIM-CAM-1.0.0.apk](https://github.com/Ananthuar/mahanaim-cam/releases/download/v1.0.0/MAHANAIM-CAM-1.0.0.apk)
- **Linux Desktop:** [MAHANAIM-CAM-1.0.0.AppImage](https://github.com/Ananthuar/mahanaim-cam/releases/download/v1.0.0/MAHANAIM-CAM-1.0.0.AppImage)

📖 **New user or church volunteer?** Read the **[Complete Step-by-Step User Guide](./USER_GUIDE.md)** — covers Windows SmartScreen/Firewall popups, installing on Android, Wi-Fi/Hotspot/USB Tethering setup, adding to OBS Studio, and troubleshooting.

---

## What is MAHANAIM CAM?

MAHANAIM CAM is an open-source smartphone webcam application designed primarily for churches, worship teams, livestreaming setups, and other organizations.

It allows an Android smartphone to act as a camera for a desktop application. The desktop application receives the live video stream over a local network.

The long-term goal is to make the phone camera available in OBS Studio and, through OBS Virtual Camera, applications such as Google Meet, Zoom, and Microsoft Teams.

### Core goals

- **Free and open source** — no subscription or account required.
- **Minimal church branding** — subtle Mahanaim Gospel Ministries corner logo on the live stream, OBS output, recordings, and snapshots (with position, size, opacity, and backdrop controls).
- **Local streaming** — no cloud-based video transmission.
- **Wireless connectivity** — connect devices over a local network or mobile hotspot.
- **WebRTC transport** — real-time video communication.
- **Cross-platform desktop architecture** — designed to support Windows and Linux.
- **Church-focused** — built with practical livestreaming needs in mind.

---

## Current Features

| Feature | Status |
|---|---|
| Android application | Implemented |
| Desktop Electron application | Implemented |
| QR-code & direct IP / USB tether pairing | Working |
| WebSocket signaling with heartbeat & auto-reconnect | Working |
| Zero-copy CameraX → WebRTC GPU pipeline | Implemented |
| High-bitrate LAN encoding (480p / 720p / 1080p, 24/30/60 FPS) | Implemented |
| Remote camera controls from desktop (DataChannel) | Implemented |
| Zoom, tap-to-focus, exposure (EV), AE/AWB lock, white balance | Implemented |
| Flash/torch, video stabilization (EIS), low-light mode | Implemented |
| Orientation lock (Auto / Landscape / Portrait) | Implemented |
| Live OBS Browser Source (`http://localhost:8766`) & Clean Feed Projector | Implemented |
| ON AIR / REC Tally Light on phone + Sanctuary Blackout / Battery Saver | Implemented |
| Local WebM recording, PNG snapshots, mirror/flip/rotate & framing grid | Implemented |
| Live phone battery & thermal health telemetry | Implemented |
| Multiple camera support | Planned |

---

## Live Camera Studio

When the Android phone successfully connects to the desktop, MAHANAIM CAM automatically opens a dedicated Live Camera Studio screen.

The screen provides:

- Live camera preview.
- Current camera information.
- Front and rear camera switching.
- Stream quality selection.
- Automatic portrait and landscape orientation.
- Stream status and session information.
- Disconnect control.

Additional hardware controls, including zoom, torch, focus and exposure, are planned for future development.

---

## Architecture Overview

The application uses separate Android and desktop components.

```text
             ANDROID PHONE
          ┌──────────────────┐
          │   Camera /       │
          │   WebRTC Camera  │
          └────────┬─────────┘
                   │
                   │ WebRTC Video
                   │
                   ▼
          ┌──────────────────┐
          │  Desktop App     │
          │  Electron +      │
          │  React           │
          └──────────────────┘
                   ▲
                   │
                   │ WebSocket Signaling
                   │
          ┌────────┴─────────┐
          │ Desktop          │
          │ Signaling Server │
          └──────────────────┘
```

The desktop application handles device pairing and signaling. WebRTC establishes the video connection between the Android phone and desktop.

The architecture is designed to support future OBS integration.

See [ARCHITECTURE.md](./ARCHITECTURE.md) for additional technical details.

---

## Technology Stack

### Android Application

- Kotlin
- Jetpack Compose
- CameraX / Android camera APIs
- WebRTC
- OkHttp WebSocket
- ML Kit Barcode Scanning

### Desktop Application

- Electron
- React
- TypeScript
- Vite
- Node.js
- WebSocket

### Shared Protocol

- TypeScript
- Shared signaling message definitions

---

## Prerequisites

### Desktop Development

- Node.js 20 or newer
- npm 10 or newer
- Git

The desktop application is currently being developed and tested on Arch Linux. The architecture is intended to support Windows 10/11.

### Android Development

- Android Studio
- Android SDK 34
- JDK 17
- Physical Android device
- Android API 26 or newer

---

## Getting Started

### 1. Clone the repository

```bash
git clone https://github.com/mahanaim/mahanaim-cam.git
cd mahanaim-cam
```

### 2. Install dependencies

```bash
npm install
```

### 3. Start the desktop application

From the project root:

```bash
npm run dev
```

This launches the Electron desktop application.

The current development configuration uses:

| Service | Address |
|---|---|
| Signaling WebSocket | `ws://localhost:8765` |
| OBS source server | `http://localhost:8766` |
| Vite development server | `http://localhost:5173` |

The signaling server also advertises the desktop's local network address for Android pairing.

### 4. Build the desktop application

```bash
npm run build
```

### 5. Build the Android application

```bash
cd apps/android-mobile
./gradlew assembleDebug
```

The debug APK is generated at:

```text
app/build/outputs/apk/debug/app-debug.apk
```

Install it using:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### 6. Connect Android to Desktop

1. Start MAHANAIM CAM on the desktop.
2. Open MAHANAIM CAM on your Android phone.
3. Scan the QR code displayed by the desktop.
4. Connect to the desktop.
5. Wait for device pairing.
6. The Live Camera Studio screen opens automatically.
7. The desktop receives the Android camera feed.

**Network note:** Both devices must be reachable on the same local network. A Wi-Fi network or a mobile hotspot can be used. Internet access is not required for local video transmission.

---

## Project Structure

```text
mahanaim-cam/
│
├── apps/
│   ├── windows-studio/
│   │   └── Electron + React + TypeScript desktop app
│   │
│   └── android-mobile/
│       └── Kotlin + Jetpack Compose Android app
│
├── packages/
│   └── protocol/
│       └── Shared signaling message definitions
│
├── docs/
│   └── Additional documentation
│
├── ARCHITECTURE.md
├── AGENTS.md
├── README.md
└── package.json
```

---

## Development Milestones

MAHANAIM CAM is being developed incrementally. Each completed milestone will be documented and committed to GitHub.

- [x] **M1 — Project Foundation**
  - Repository and project structure
  - Android and desktop application scaffolding
  - Shared signaling protocol

- [x] **M2 — Device Pairing and Signaling**
  - Desktop WebSocket signaling server
  - Android WebSocket client
  - QR-code pairing
  - Device connection management

- [x] **M3 — Initial WebRTC Video Streaming**
  - WebRTC offer/answer negotiation
  - Android camera capture
  - Live video transmission
  - Desktop video preview

- [x] **M4 — Video Quality and Performance**
  - Initial video quality controls
  - Improve frame rate and latency
  - Optimize bitrate and resolution
  - Improve video stability

- [x] **M5 — OBS Integration**
  - Live OBS Browser Source
  - OBS Virtual Camera compatibility
  - Streaming workflow testing

- [x] **M6 — Camera Controls**
  - [x] Front and rear camera switching
  - [x] Automatic portrait/landscape orientation
  - [x] Initial resolution selection
  - [x] Zoom and focus controls
  - [x] Exposure and torch controls
  - [x] Complete camera settings panel

- [x] **M7 — USB Connectivity**
  - USB tethering support
  - Automatic desktop discovery
  - Connection reliability improvements

- [x] **M8 — Multiple Cameras**
  - Multiple Android device connections
  - Camera selection and management

- [x] **M9 — Audio Support**
  - Optional audio transmission
  - Audio/video synchronization

- [x] **M10 — Windows Release**
  - Windows packaging
  - Installer creation
  - Windows 10/11 testing

---

## Contributing

Contributions, suggestions, and improvements are welcome.

Please read [AGENTS.md](./AGENTS.md) for project conventions and architecture constraints before making changes.

---

## 📄 License

Mahanaim Cam is free and open-source software licensed under the
[MIT License](LICENSE).

All application features are available free of charge.

The branding and logo of Mahanaim Gospel Ministries International
are excluded from the MIT License. See the
[Branding Notice](BRANDING.md) for details.

---

**MAHANAIM CAM** is developed for the Mahanaim Gospel Team and the wider church community.

*Your Phone. Your Camera. Your Church.*
