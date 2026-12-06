import * as fs from 'node:fs';
import * as path from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const studioDir = path.resolve(__dirname, '..');
const stageDir = path.join(studioDir, 'dist-app');
const pkg = JSON.parse(fs.readFileSync(path.join(studioDir, 'package.json'), 'utf8'));

fs.rmSync(stageDir, { recursive: true, force: true });
fs.mkdirSync(stageDir, { recursive: true });

fs.cpSync(path.join(studioDir, 'dist'), path.join(stageDir, 'dist'), { recursive: true });
fs.cpSync(path.join(studioDir, 'resources'), path.join(stageDir, 'resources'), { recursive: true });

// Standalone package.json with zero runtime dependencies (main & renderer are fully bundled).
const appPkg = {
    name: 'mahanaim-cam',
    productName: 'MAHANAIM CAM',
    version: pkg.version,
    description: pkg.description,
    homepage: 'https://github.com/Ananthuar/mahanaim-cam',
    author: 'MAHANAIM CAM <noreply@mahanaim.cam>',
    main: 'dist/main/index.js',
};

fs.writeFileSync(path.join(stageDir, 'package.json'), JSON.stringify(appPkg, null, 2) + '\n');
console.log('[stage-dist] Prepared standalone Electron app in', stageDir);
