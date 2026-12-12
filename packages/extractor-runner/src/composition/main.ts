import { processLog, protocolStream } from './stdio/capture-stdio.js';
import { packageVersion } from './package-version.js';
import { ProtocolOutput } from './stdio/protocol-output.js';
import { StdioHost } from './stdio/stdio-host.js';
import { runManualCommand } from './cli/manual-commands.js';
import { cleanupOrphans } from '../infrastructure/process/orphan-cleanup.js';

const version = packageVersion();
const [command, ...args] = process.argv.slice(2);
const log = (line: string) => processLog.write({ level: 'info', message: line });

if (command === 'solver') {
  // The same launch command starts the solver process (Playwright loads only on this path).
  await import('./solver/main.js');
} else if (command && ['verify-package', 'search', 'pages'].includes(command)) {
  process.exitCode = await runManualCommand(command, args, (line) => protocolStream.write(line + '\n'));
} else if (command) {
  log('Usage: runner [solver | verify-package|search|pages --packages-root <dir> --hash <sha256> --manifest <file|-> ...]');
  process.exitCode = 64;
} else {
  const runtimeDirectory = process.env.MANGA_RUNTIME_DIRECTORY ?? '.build/runner-runtime';

  await cleanupOrphans(log);
  new StdioHost({
    input: process.stdin,
    output: new ProtocolOutput(protocolStream),
    version,
    runner: { runtimeDirectory, log, records: processLog },
    exit: (code) => {
      protocolStream.end(() => process.exit(code));
    },
  }).start();
}
