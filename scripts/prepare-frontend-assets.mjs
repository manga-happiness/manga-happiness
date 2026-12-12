import { cp, mkdir, rm } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

// Distribute the exact, unmodified noVNC source alongside the compiled MPL-2.0 client.
const root = fileURLToPath(new URL('../', import.meta.url));
const parent = path.resolve(root, 'frontend/.angular/third-party');
const target = path.resolve(parent, 'novnc');

if (!target.startsWith(parent + path.sep) || path.basename(target) !== 'novnc') {
  throw new Error('Invalid generated asset target');
}

await mkdir(parent, { recursive: true });
await rm(target, { recursive: true, force: true, maxRetries: 5, retryDelay: 100 });
await cp(path.join(root, 'node_modules/@novnc/novnc'), target, { recursive: true });
