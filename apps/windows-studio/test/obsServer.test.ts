import { describe, it, expect } from 'vitest';
import * as http from 'http';
import { ObsSourceServer } from '../src/main/obs-source/server';

describe('ObsSourceServer port conflict handling', () => {
    it('falls back cleanly to the next port instead of crashing with EADDRINUSE', async () => {
        const blocker = http.createServer();
        await new Promise<void>(resolve => blocker.listen(0, '0.0.0.0', () => resolve()));
        const addr = blocker.address();
        const busyPort = typeof addr === 'object' && addr ? addr.port : 18766;

        const obsServer = new ObsSourceServer(busyPort);
        try {
            await obsServer.start(5);
            expect(obsServer.port).toBeGreaterThan(busyPort);
        } finally {
            await obsServer.stop();
            await new Promise<void>(resolve => blocker.close(() => resolve()));
        }
    });
});
