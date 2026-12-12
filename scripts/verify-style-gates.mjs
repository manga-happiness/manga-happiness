import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdir, readFile, unlink, writeFile } from 'node:fs/promises';
import { basename, dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../', import.meta.url));
const probes = [
  ['packages/extractor-sdk/src/style-gate-probe.test.ts', 'let styleGateProbe = 1;\nconsole.log(styleGateProbe);\n', 'lint', 'lint:fix'],
  ['style-gate-probe.json', '{"styleGateProbe":true,"value":1}', 'format:check', 'format'],
];
const npm = (name) => [process.execPath, [process.env.npm_execpath, 'run', name]];
// The Gradle daemon is reused, so a CI job that already ran Gradle pays no second startup.
const gradle = (name) => (process.platform === 'win32' ? ['cmd.exe', ['/d', '/c', '.\\gradlew.bat', name]] : ['./gradlew', [name]]);

function run([command, args], expected) {
  const result = spawnSync(command, args, { cwd: root, encoding: 'utf8', timeout: 120000 });

  if (result.error) {
    throw result.error;
  }

  assert.equal(result.status, expected, result.stdout + result.stderr);

  return result.stdout + result.stderr;
}

async function verify(file, content, check, fix, launcher) {
  const path = resolve(root, file);

  await mkdir(dirname(path), { recursive: true });
  await writeFile(path, content, { flag: 'wx' });

  try {
    const rejection = run(launcher(check), 1);

    // A launcher that cannot start also exits with 1; only a rejection naming the probe counts.
    assert.ok(rejection.includes(basename(file)), `${check} must reject the probe ${file}:\n${rejection}`);
    assert.equal(await readFile(path, 'utf8'), content, `${check} must not rewrite files`);

    if (process.argv.includes('--check-only')) {
      console.log(`${check}: rejected violation without writes.`);

      return;
    }

    run(launcher(fix), 0);
    const corrected = await readFile(path, 'utf8');

    assert.notEqual(corrected, content, `${fix} must correct the probe`);
    run(launcher(check), 0);
    assert.equal(await readFile(path, 'utf8'), corrected, `${check} must remain read-only`);
    console.log(`${check}: rejected violation without writes; ${fix}: corrected; check passed.`);
  } finally {
    await unlink(path);
  }
}

if (!process.env.npm_execpath) {
  throw new Error('Run through npm run verify:style');
}

// `--kotlin` proves only the ktlint gates; without it, only the ESLint and Prettier gates.
if (!process.argv.includes('--kotlin')) {
  for (const probe of probes) {
    await verify(...probe, npm);
  }
} else {
  await verify(
    'backend/domain/src/test/kotlin/StyleGateProbe.kt',
    'package app.mangahappiness.domain\n\nfun styleGateProbe( )=1\n',
    'ktlintCheck',
    'ktlintFormat',
    gradle,
  );
  await verify('style-gate-probe.gradle.kts', 'val styleGateProbe=1\n', 'ktlintCheck', 'ktlintFormat', gradle);
}
