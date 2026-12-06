import { describe, it, expect } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import App from '../src/renderer/App';
import { withLanBitrateHints } from '../src/renderer/lib/webrtcUtils';

describe('App', () => {
    it('renders the app header with MAHANAIM CAM title', async () => {
        render(<App />);
        await waitFor(() => {
            expect(screen.getAllByText('MAHANAIM CAM').length).toBeGreaterThan(0);
        });
    });

    it('renders the device panel with empty state message', async () => {
        render(<App />);
        await waitFor(() => {
            expect(screen.getByTestId('device-panel')).toBeInTheDocument();
        });
        expect(screen.getByText(/Waiting for Android connection/i)).toBeInTheDocument();
    });

    it('renders the status bar with signaling and OBS ports', async () => {
        render(<App />);
        const statusBar = await screen.findByTestId('status-bar');
        expect(statusBar).toHaveTextContent('8765');
        expect(statusBar).toHaveTextContent('8766');
    });

    it('renders remote camera controls and OBS output controls', async () => {
        render(<App />);
        await waitFor(() => {
            expect(screen.getByRole('heading', { name: 'Phone camera' })).toBeInTheDocument();
        });
        expect(screen.getByRole('heading', { name: 'OBS & Virtual Cam' })).toBeInTheDocument();
        expect(screen.getByText('Virtual Webcam')).toBeInTheDocument();
        expect(screen.getByRole('button', { name: 'Open Projector' })).toBeInTheDocument();
        expect(screen.getByRole('button', { name: 'Copy Media Source URL' })).toBeInTheDocument();
    });
});

describe('withLanBitrateHints', () => {
    it('adds Google bitrate hints to H264 and VP8 video codecs', () => {
        const sdp = [
            'v=0',
            'm=video 9 UDP/TLS/RTP/SAVPF 96 98',
            'a=rtpmap:96 H264/90000',
            'a=fmtp:96 level-asymmetry-allowed=1;packetization-mode=1',
            'a=rtpmap:98 VP8/90000',
        ].join('\r\n');

        const tuned = withLanBitrateHints(sdp, 6000, 1800, 25000);
        expect(tuned).toContain(
            'a=fmtp:96 level-asymmetry-allowed=1;packetization-mode=1;x-google-start-bitrate=6000;x-google-min-bitrate=1800;x-google-max-bitrate=25000'
        );
        expect(tuned).toContain(
            'a=fmtp:98 x-google-start-bitrate=6000;x-google-min-bitrate=1800;x-google-max-bitrate=25000'
        );
    });
});
