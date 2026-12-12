import { processLog, protocolStream } from '../stdio/capture-stdio.js';
import { registerHooks } from 'node:module';
import { packageVersion } from '../package-version.js';
import { ProtocolOutput } from '../stdio/protocol-output.js';
import { SolverHost } from './solver-host.js';
import { cleanupOrphans } from '../../infrastructure/process/orphan-cleanup.js';

/* Entry point of the solver process, started by the backend for each granted solver slot. */
const version = packageVersion();
const log = (line: string) => processLog.write({ level: 'info', message: line });

// A downloaded runner release uses the Playwright library of the image, which matches its Chromium.
if (process.env.MANGA_PLAYWRIGHT_ENTRY) {
  const playwright = process.env.MANGA_PLAYWRIGHT_ENTRY;

  registerHooks({
    resolve: (specifier, context, next) =>
      specifier === 'playwright' ? { url: playwright, shortCircuit: true } : next(specifier, context),
  });
}

await cleanupOrphans(log);
new SolverHost({
  input: process.stdin,
  output: new ProtocolOutput(protocolStream),
  version,
  runtimeDirectory: process.env.MANGA_RUNTIME_DIRECTORY ?? '.build/runner-runtime',
  log,
  ...(process.env.MANGA_SOLVER_HEADLESS === 'true' ? { headless: true } : {}),
  exit: (code) => {
    protocolStream.end(() => process.exit(code));
  },
}).start();
