// Launch wrapper of the Kotlin integration tests: `node kotlin-runner.mjs <outage file> <runner main.js> [args]`.
// While the outage file exists the runner "cannot start" (exits before its handshake), so backend
// tests can simulate an unavailable runner without changing their launch command. While
// `<outage file>.levels` exists the runner announces only the contract levels it lists (comma
// separated), so tests can simulate a runner released before a newer level.
import { existsSync, readFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';

const [outage, main, ...rest] = process.argv.slice(2);

if (!outage || !main) {
  process.stderr.write('Usage: kotlin-runner.mjs <outage file> <runner main.js> [args]\n');
  process.exit(64);
}

if (existsSync(outage)) {
  process.stderr.write('Simulated runner outage\n');
  process.exit(1);
}

if (existsSync(`${outage}.levels`)) {
  const { CONTRACT_LEVELS } = await import('@manga-happiness/runtime-protocol');
  const announced = readFileSync(`${outage}.levels`, 'utf8').trim().split(',');

  CONTRACT_LEVELS.splice(0, CONTRACT_LEVELS.length, ...CONTRACT_LEVELS.filter((level) => announced.includes(level)));
}

process.argv = [process.argv[0], main, ...rest];
await import(pathToFileURL(main).href);
