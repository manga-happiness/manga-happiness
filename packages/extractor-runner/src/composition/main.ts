import { processLog, protocolStream } from './stdio/capture-stdio.js';
import { packageVersion } from './package-version.js';
import { ProtocolOutput } from './stdio/protocol-output.js';
import { StdioHost } from './stdio/stdio-host.js';
import { runManualCommand } from './cli/manual-commands.js';
import { loadNetworkClient, NETWORK_CLIENT_EXIT_CODE } from './network-client.js';
import { cleanupOrphans } from '../infrastructure/process/orphan-cleanup.js';

const version = packageVersion();
const [command, ...args] = process.argv.slice(2);
const log = (line: string) => processLog.write({ level: 'info', message: line });

if (command === 'solver') {
  // The same launch command starts the solver process (Playwright loads only on this path).
  await import('./solver/main.js');
} else if (command === 'verify-package') {
  process.exitCode = await runManualCommand(command, args, (line) => protocolStream.write(line + '\n'));
} else if (command === 'search' || command === 'pages') {
  process.exitCode = (await loadNetworkClient(processLog))
    ? await runManualCommand(command, args, (line) => protocolStream.write(line + '\n'))
    : NETWORK_CLIENT_EXIT_CODE;
} else if (command) {
  log('Usage: runner [solver | verify-package|search|pages --packages-root <dir> --hash <sha256> --manifest <file|-> ...]');
  process.exitCode = 64;
} else if (!(await loadNetworkClient(processLog))) {
  // Before `hello`: the backend sees a start that ended before its handshake and keeps the reason in its log.
  process.exitCode = NETWORK_CLIENT_EXIT_CODE;
} else {
  const runtimeDirectory = process.env.MANGA_RUNTIME_DIRECTORY ?? '.build/runner-runtime';

  await cleanupOrphans(log);
  new StdioHost({
    input: process.stdin,
    output: new ProtocolOutput(protocolStream),
    version,
    ...(process.env.MANGA_REPORT_SDK_VERSION === '1'
      ? { sdkVersion: packageVersion(import.meta.resolve('@manga-happiness/extractor-sdk')) }
      : {}),
    runner: { runtimeDirectory, log, records: processLog },
    exit: (code) => {
      protocolStream.end(() => process.exit(code));
    },
  }).start();
}
