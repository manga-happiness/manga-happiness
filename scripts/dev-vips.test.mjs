import assert from 'node:assert/strict';
import { mkdtemp, readFile, realpath, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { container, dockerArguments, downloadDirectory, runDevVips, translateArgument } from './dev-vips.mjs';

const windows = path.win32;
const posix = path.posix;

test('resolves the download directory as the backend does', () => {
  assert.equal(downloadDirectory({}, windows, 'C:\\Projetos\\manga'), 'C:\\Projetos\\manga\\downloads');
  assert.equal(downloadDirectory({ MANGA_DOWNLOAD_DIRECTORY: 'D:/data/downloads' }, windows, 'C:\\repo'), 'D:\\data\\downloads');
  assert.equal(downloadDirectory({}, posix, '/home/dev/manga'), '/home/dev/manga/downloads');
  assert.equal(downloadDirectory({ MANGA_DOWNLOAD_DIRECTORY: 'data/../files' }, posix, '/repo'), '/repo/files');
});

test('translates Windows paths with either separator and any letter case', () => {
  const directory = 'C:\\Projetos\\manga\\downloads';

  assert.equal(
    translateArgument('C:\\Projetos\\manga\\downloads\\staging\\1\\001.jpg', directory, windows),
    '/downloads/staging/1/001.jpg',
  );
  assert.equal(
    translateArgument('C:/Projetos/manga/downloads/library/Work [EN]/001.png', directory, windows),
    '/downloads/library/Work [EN]/001.png',
  );
  assert.equal(translateArgument('c:\\projetos\\MANGA\\downloads\\a.webp', directory, windows), '/downloads/a.webp');
  assert.equal(translateArgument('C:\\Projetos\\manga\\downloads', directory, windows), '/downloads');
  assert.equal(translateArgument('C:\\Projetos\\manga\\downloads\\..x\\a.gif', directory, windows), '/downloads/..x/a.gif');
});

test('translates POSIX paths', () => {
  const directory = '/home/dev/manga/downloads';

  assert.equal(
    translateArgument('/home/dev/manga/downloads/staging/.processing/2/page.avif', directory, posix),
    '/downloads/staging/.processing/2/page.avif',
  );
  assert.equal(translateArgument('/home/dev/manga/downloads/', directory, posix), '/downloads');
});

test('keeps a libvips options suffix after the translated path', () => {
  assert.equal(
    translateArgument('C:\\m\\downloads\\out\\001.webp[Q=80,strip]', 'C:\\m\\downloads', windows),
    '/downloads/out/001.webp[Q=80,strip]',
  );
  assert.equal(translateArgument('/m/downloads/in.gif[n=-1]', '/m/downloads', posix), '/downloads/in.gif[n=-1]');
});

test('keeps relative arguments unchanged', () => {
  for (const argument of ['copy', 'crop', '0', '1600', '--vips-concurrency=1', '-f', 'width', 'x[1]']) {
    assert.equal(translateArgument(argument, 'C:\\m\\downloads', windows), argument);
    assert.equal(translateArgument(argument, '/m/downloads', posix), argument);
  }
});

test('refuses absolute paths outside the download directory', () => {
  for (const argument of [
    'C:\\m\\other\\a.jpg',
    'C:\\m\\downloads-old\\a.jpg',
    'D:\\m\\downloads\\a.jpg',
    'C:\\m\\downloads\\..\\secret.jpg',
    '\\\\server\\share\\a.jpg',
    'C:\\m\\a.jpg[Q=1]',
  ]) {
    assert.throws(() => translateArgument(argument, 'C:\\m\\downloads', windows), /outside the download directory/);
  }

  for (const argument of ['/etc/passwd', '/m/downloads-old/a.jpg', '/m/downloads/../a.jpg', '/m/a.jpg[Q=1]']) {
    assert.throws(() => translateArgument(argument, '/m/downloads', posix), /outside the download directory/);
  }
});

test('builds the docker exec command and accepts only libvips tools', () => {
  assert.deepEqual(dockerArguments('vipsheader', ['-f', 'width', '/m/downloads/a.jpg'], { directory: '/m/downloads', flavor: posix }), [
    'exec',
    '-i',
    container,
    'vipsheader',
    '-f',
    'width',
    '/downloads/a.jpg',
  ]);
  assert.deepEqual(
    dockerArguments('vips', ['copy', '/m/downloads/a.png', '/m/downloads/a.webp[Q=75]'], {
      directory: '/m/downloads',
      flavor: posix,
      user: '1000:1000',
    }),
    ['exec', '-i', '-u', '1000:1000', container, 'vips', 'copy', '/downloads/a.png', '/downloads/a.webp[Q=75]'],
  );
  assert.throws(() => dockerArguments('sh', ['-c', 'id'], { directory: '/m/downloads', flavor: posix }), /Unknown tool sh/);
  assert.throws(() => dockerArguments(undefined, [], { directory: '/m/downloads', flavor: posix }), /Unknown tool \(none\)/);
});

test('translates both splitter paths literally on Windows and POSIX', () => {
  for (const [flavor, directory] of [
    [windows, 'C:\\m\\downloads'],
    [posix, '/m/downloads'],
  ]) {
    const args = [flavor.join(directory, 'staging', 'page.png'), flavor.join(directory, 'staging', 'parts [1]'), '30000'];

    assert.deepEqual(dockerArguments('manga-vips-split', args, { directory, flavor }), [
      'exec',
      '-i',
      container,
      'manga-vips-split',
      '/downloads/staging/page.png',
      '/downloads/staging/parts [1]',
      '30000',
    ]);
  }
});

async function stub(context) {
  const directory = await mkdtemp(path.join(await realpath(tmpdir()), 'dev-vips-'));
  const script = path.join(directory, 'docker.mjs');

  context.after(() => rm(directory, { recursive: true, force: true }));
  await writeFile(
    script,
    "import { writeFileSync } from 'node:fs';\nconst [output, code, ...rest] = process.argv.slice(2);\nwriteFileSync(output, JSON.stringify(rest));\nprocess.exit(Number(code));\n",
  );

  return { directory, script, output: path.join(directory, 'arguments.json') };
}

test('runs docker exec with translated arguments and returns its exit code', async (context) => {
  const { directory, script, output } = await stub(context);
  const environment = { MANGA_DOWNLOAD_DIRECTORY: directory };
  const page = path.join(directory, 'library', 'page.jpg');

  for (const code of [0, 1, 7]) {
    assert.equal(
      await runDevVips(['vipsheader', '-f', 'width', page], { environment, docker: [process.execPath, script, output, String(code)] }),
      code,
    );
  }

  const received = JSON.parse(await readFile(output, 'utf8'));

  assert.deepEqual(received.slice(0, 2), ['exec', '-i']);
  assert.deepEqual(received.slice(-5), [container, 'vipsheader', '-f', 'width', '/downloads/library/page.jpg']);
});

test('refuses before running docker when a path is outside the download directory', async (context) => {
  const { directory, script, output } = await stub(context);
  const outside = path.join(path.dirname(directory), 'elsewhere.jpg');
  const code = await runDevVips(['vips', 'copy', outside, path.join(directory, 'a.webp')], {
    environment: { MANGA_DOWNLOAD_DIRECTORY: directory },
    docker: [process.execPath, script, output, '0'],
  });

  assert.equal(code, 2);
  await assert.rejects(readFile(output), { code: 'ENOENT' });
});

test('reports a missing docker executable', async (context) => {
  const { directory } = await stub(context);

  assert.equal(
    await runDevVips(['vips', '--version'], {
      environment: { MANGA_DOWNLOAD_DIRECTORY: directory },
      docker: [path.join(directory, 'missing-docker')],
    }),
    127,
  );
});
