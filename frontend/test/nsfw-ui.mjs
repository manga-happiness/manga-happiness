/* global document -- evaluated only inside the test browser. */
// The NSFW classification against the real application and the fixture runner, with the controlled
// source installed as NSFW: the "Ocultar NSFW" switch (keyboard, accessible name, both languages),
// the default preference, the search URL rule without new source queries, the work editor with its
// conflict, direct access and the confirmed bulk disable in "Configurações do servidor".
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { existsSync } from 'node:fs';
import { mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { createServer } from 'node:net';
import { crc32, gzipSync } from 'node:zlib';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { chromium } from 'playwright';
import { runnerArguments, storeControlledSource } from './runner-fixture.mjs';

const project = path.resolve(fileURLToPath(new URL('../../', import.meta.url)));
const owned = await mkdtemp(path.join(tmpdir(), 'manga-nsfw-'));
const artifacts = path.join(project, '.build/nsfw-ui');
const token = randomBytes(32).toString('hex');
const children = [];
const delay = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const WORK = { sourceId: 'test.kotlin', mangaId: '9007199254740993', title: 'Wire round trip' };
let browser;
let page;

const launch = (command, args) => {
  const child = spawn(command, args, { cwd: project, env: process.env, windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'] });

  children.push(child);

  return child;
};

const freePort = () =>
  new Promise((resolve, reject) => {
    const server = createServer();

    server.once('error', reject);
    server.listen(0, '127.0.0.1', () => {
      const { port } = server.address();

      server.close(() => resolve(port));
    });
  });

/** A stored (uncompressed) ZIP of [files], enough for a CBZ the import validates by its real headers. */
const zip = (files) => {
  const locals = [];
  const centrals = [];
  let offset = 0;

  for (const [name, data] of files) {
    const fileName = Buffer.from(name);
    const crc = crc32(data);
    const local = Buffer.alloc(30);

    local.writeUInt32LE(0x04034b50, 0);
    local.writeUInt16LE(20, 4);
    local.writeUInt32LE(crc, 14);
    local.writeUInt32LE(data.length, 18);
    local.writeUInt32LE(data.length, 22);
    local.writeUInt16LE(fileName.length, 26);
    const central = Buffer.alloc(46);

    central.writeUInt32LE(0x02014b50, 0);
    central.writeUInt16LE(20, 4);
    central.writeUInt16LE(20, 6);
    central.writeUInt32LE(crc, 16);
    central.writeUInt32LE(data.length, 20);
    central.writeUInt32LE(data.length, 24);
    central.writeUInt16LE(fileName.length, 28);
    central.writeUInt32LE(offset, 42);
    locals.push(local, fileName, data);
    centrals.push(central, fileName);
    offset += local.length + fileName.length + data.length;
  }

  const directory = Buffer.concat(centrals);
  const end = Buffer.alloc(22);

  end.writeUInt32LE(0x06054b50, 0);
  end.writeUInt16LE(files.length, 8);
  end.writeUInt16LE(files.length, 10);
  end.writeUInt32LE(directory.length, 12);
  end.writeUInt32LE(offset, 16);

  return Buffer.concat([...locals, directory, end]);
};

/** A Mihon backup (protobuf, gzip) with one work the server catalog does not have. */
const mihonBackup = () => {
  const varint = (value) => {
    const out = [];
    let rest = BigInt(value);

    while (rest > 0x7fn) {
      out.push(Number((rest & 0x7fn) | 0x80n));
      rest >>= 7n;
    }

    out.push(Number(rest));

    return Buffer.from(out);
  };
  const tag = (number, wire) => varint((number << 3) | wire);
  const bytes = (number, value) => Buffer.concat([tag(number, 2), varint(value.length), value]);
  const text = (number, value) => bytes(number, Buffer.from(value, 'utf8'));
  const long = (number, value) => Buffer.concat([tag(number, 0), varint(value)]);
  const work = (url, title) => bytes(1, Buffer.concat([long(1, 4242), text(2, url), text(3, title), long(17, 0)]));

  return gzipSync(
    Buffer.concat([work('/manga/fora-do-catalogo', 'Fora do catálogo'), bytes(101, Buffer.concat([text(1, 'Fixture'), long(2, 4242)]))]),
  );
};

await mkdir(artifacts, { recursive: true });
const headers = path.join(owned, 'business/distribution-credentials');

await mkdir(headers, { recursive: true });
await writeFile(path.join(headers, 'headers.json'), JSON.stringify({ version: 1, migrationComplete: true, entries: {} }));

try {
  const controlPath = path.join(owned, 'source-control.json');

  await writeFile(controlPath, JSON.stringify({ chapterCount: 2 }));
  await storeControlledSource(project, path.join(owned, 'business'), { control: controlPath });
  const port = await freePort();
  const base = `http://127.0.0.1:${port}`;
  const java = process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME, 'bin', process.platform === 'win32' ? 'java.exe' : 'java') : 'java';
  const fixtures = (name) => 'filesystem:' + path.join(project, `backend/server/src/test/resources/db/${name}`).replaceAll('\\', '/');
  const server = launch(java, [
    '--enable-native-access=ALL-UNNAMED',
    '-jar',
    'backend/server/build/executable/server.jar',
    `--manga.port=${port}`,
    '--manga.bind=127.0.0.1',
    ...runnerArguments(project, owned),
    '--manga.secrets-key=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=',
    `--manga.data-directory=${path.join(owned, 'business')}`,
    `--manga.download-directory=${path.join(owned, 'downloads')}`,
    '--manga.scheduler-enabled=false',
    `--manga.public-url=${base}`,
    `--manga.sqlite.migration-locations=classpath:db/migration,${fixtures('ui-smoke')},${fixtures('ui-nsfw')}`,
    `--manga.static-directory=${path.join(project, 'frontend/dist/browser')}`,
  ]);
  let logs = '';

  for (const stream of [server.stdout, server.stderr]) {
    stream.on('data', (data) => {
      logs = (logs + data.toString().replaceAll(token, '[redacted]')).slice(-64_000);
    });
  }

  const started = Date.now();

  while (
    !(await fetch(`${base}/api/health`).then(
      (response) => response.ok,
      () => false,
    ))
  ) {
    if (server.exitCode !== null || Date.now() - started > 60_000) {
      throw new Error(`Application startup failed: ${logs}`);
    }

    await delay(200);
  }

  const caller =
    (cookie) =>
    async (target, init = {}) => {
      const response = await fetch(base + target, {
        ...init,
        headers: { 'Content-Type': 'application/json', Origin: base, ...init.headers, Cookie: cookie },
      });
      const text = await response.text();

      return { status: response.status, body: text ? JSON.parse(text) : null };
    };
  const signIn = async (route, username, password) => {
    const response = await fetch(`${base}/api${route}`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Origin: base },
      body: JSON.stringify({ username, password }),
    });

    assert.equal(response.status, 200, `${username} signs in`);

    return response.headers
      .getSetCookie()
      .find((cookie) => cookie.startsWith('manga_session='))
      .split(';')[0];
  };
  const adminCookie = await signIn('/setup', 'admin', 'admin-password');
  const admin = caller(adminCookie);

  for (const [username, role] of [
    ['ana', 'reader'],
    ['bia', 'curator'],
    ['caio', 'reader'],
  ]) {
    assert.equal(
      (await admin('/api/users', { method: 'POST', body: JSON.stringify({ username, password: `${username}-password`, role }) })).status,
      200,
    );
  }

  const anaCookie = await signIn('/auth/login', 'ana', 'ana-password');
  const biaCookie = await signIn('/auth/login', 'bia', 'bia-password');
  const caioCookie = await signIn('/auth/login', 'caio', 'caio-password');
  const ana = caller(anaCookie);

  // The curator saves the work of the NSFW source; propagation copies Yes.
  assert.equal((await admin(`/api/catalog/${WORK.sourceId}/search`, { method: 'POST', body: '{"query":"Wire"}' })).status, 200);
  const saved = await admin(`/api/library/${WORK.sourceId}/${WORK.mangaId}`, { method: 'PUT', body: '{}' });

  assert.equal(saved.status, 200, JSON.stringify(saved.body));
  const libraryId = saved.body.manga.libraryId;

  assert.equal(saved.body.manga.nsfwClassification, 'YES');
  assert.equal(
    (await ana('/api/me/library/entries', { method: 'POST', body: JSON.stringify({ libraryIds: [libraryId] }) })).status < 300,
    true,
  );

  const chrome = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe';
  const executablePath = process.env.MANGA_BROWSER_EXECUTABLE || (process.platform === 'win32' && existsSync(chrome) ? chrome : undefined);

  browser = await chromium.launch({ headless: true, ...(executablePath ? { executablePath } : {}) });
  const errors = [];
  const open = async (cookie, locale = 'pt-BR') => {
    const context = await browser.newContext({ viewport: { width: 1280, height: 900 }, locale });
    const value = cookie.split('=')[1];

    await context.addCookies([{ name: 'manga_session', value, url: base }]);
    const opened = await context.newPage();

    opened.on('pageerror', (error) => errors.push(error.message));

    return opened;
  };
  const toggle = (name) => page.getByRole('switch', { name });
  // The NSFW filter of a list: a group of two pressed buttons, hide first and show second.
  const nsfwFilter = () => page.locator('app-nsfw-toggle').first().getByRole('group');
  const nsfwChoice = (hide) =>
    nsfwFilter()
      .getByRole('button')
      .nth(hide ? 0 : 1);
  const hidingNsfw = async () => (await nsfwChoice(true).getAttribute('aria-pressed')) === 'true';
  const flipNsfw = async () => {
    const hide = !(await hidingNsfw());

    await nsfwChoice(hide).click();
    await page.waitForFunction(
      (pressed) =>
        document.querySelector('app-nsfw-toggle [role="group"] [role="button"]')?.getAttribute('aria-pressed') === String(pressed),
      hide,
    );
    await delay(100);
  };
  const card = () => page.getByText(WORK.title, { exact: true });

  // 4.1/4.2: the personal library starts hiding the work; the switch has an accessible name and
  // answers the keyboard; showing NSFW lists it again.
  page = await open(anaCookie);
  await page.goto(`${base}/my-library`);
  await nsfwFilter().waitFor();
  assert.equal(await page.getByRole('group', { name: 'Conteúdo NSFW' }).count(), 1, 'the filter is named by its label');
  assert.equal(await hidingNsfw(), true, 'the filter starts from the preference');
  await page
    .getByText(/Nenhuma obra|Nenhum resultado|não corresponde/i)
    .first()
    .waitFor({ timeout: 10_000 })
    .catch(() => {});
  assert.equal(await card().count(), 0, 'the NSFW work is hidden');
  await nsfwChoice(false).focus();
  await page.keyboard.press('Space');
  await card().first().waitFor();
  assert.equal(await hidingNsfw(), false);
  await page.getByRole('heading', { level: 1 }).click();
  await page.screenshot({ path: path.join(artifacts, 'library-shown.png') });

  // 4.5: direct access is never blocked; a reader sees only the effective value.
  await page.goto(`${base}/manga/${WORK.sourceId}/${libraryId}`);
  await page.locator('app-work-nsfw').getByText('É NSFW').waitFor();
  assert.equal(await page.getByRole('combobox', { name: 'Classificação NSFW' }).count(), 0, 'readers have no editor');
  await page.locator('app-work-nsfw').scrollIntoViewIfNeeded();
  await page.screenshot({ path: path.join(artifacts, 'work-reader.png') });

  // 4.6: the preference starts the next list with the switch off.
  await page.goto(`${base}/preferences`);
  const preference = toggle('Ocultar obras NSFW por padrão');

  await preference.waitFor();
  assert.equal(await preference.isChecked(), true);
  await preference.click();
  assert.equal((await ana('/api/me/nsfw-preference')).body.hideNsfw, true, 'nothing is saved before "Salvar"');
  await page.getByRole('button', { name: 'Salvar', exact: true }).click();
  await page.getByText('Preferências salvas.').waitFor();
  assert.equal((await ana('/api/me/nsfw-preference')).body.hideNsfw, false, 'the preference is on the server');
  await page.goto(`${base}/my-library`);
  await card().first().waitFor();
  assert.equal(await hidingNsfw(), false);

  // 4.3: a source search keeps the choice in the URL only when it differs from the preference, filters
  // the returned page and never asks the source again; a global search keeps only the text.
  await page.close();
  const bia = caller(biaCookie);
  const setNsfwDefault = (hideNsfw) => bia('/api/me/nsfw-preference', { method: 'PUT', body: JSON.stringify({ hideNsfw }) });
  const previousDefault = (await bia('/api/me/nsfw-preference')).body.hideNsfw;

  assert.equal((await setNsfwDefault(false)).status, 200);
  page = await open(biaCookie);
  const searches = [];

  page.on('request', (request) => {
    if (request.url().includes('/api/catalog/') && request.url().includes('/search')) searches.push(request.url());
  });
  await page.goto(`${base}/search?source=${WORK.sourceId}&query=Wire`);
  await card().first().waitFor();
  const before = searches.length;

  await flipNsfw();
  await page.getByText('Todos os resultados desta página foram ocultados pelo filtro NSFW.').waitFor();
  await page.waitForURL(/nsfw=hide/);
  assert.equal(searches.length, before, 'switching never queries the source');
  await flipNsfw();
  await card().first().waitFor();
  await page.waitForURL((url) => !url.searchParams.has('nsfw'));
  await page.goto(`${base}/search?query=Wire`);
  await card().first().waitFor();
  await flipNsfw();
  await page.waitForTimeout(300);
  assert.equal(new URL(page.url()).searchParams.has('nsfw'), false, 'the global search keeps only the text');
  assert.equal(await card().count(), 0);
  await page.close();
  assert.equal((await setNsfwDefault(previousDefault)).status, 200);

  // 4.5: the curator edits the classification; a concurrent change answers 409 and the page reloads it.
  page = await open(biaCookie);
  await page.goto(`${base}/manga/${WORK.sourceId}/${libraryId}`);
  const editor = page.getByRole('combobox', { name: 'Classificação NSFW' });
  const summary = page.locator('app-work-nsfw');
  const choose = async (label) => {
    await editor.click();
    await page.getByRole('option', { name: label, exact: true }).click();
  };

  await editor.waitFor();
  await page.screenshot({ path: path.join(artifacts, 'work-curator.png') });
  await choose('Não');
  await summary.getByText('Não é NSFW').waitFor();
  await page.screenshot({ path: path.join(artifacts, 'work-curator-no.png') });
  const concurrent = await admin(`/api/library/entries/${libraryId}/nsfw`, {
    method: 'PUT',
    body: JSON.stringify({ value: 'YES', expected: 'NO' }),
  });

  assert.equal(concurrent.status, 200);
  await choose('Herdar da fonte');
  await page.getByText(/A classificação desta obra mudou/).waitFor();
  await summary.getByText('É NSFW').waitFor();
  await page.close();

  // 4.4: review screens hide only NSFW suggestions; items that need a decision and choices made stay.
  // The Mihon destination picker of a personal import (the work still waits for the reader's choice).
  page = await open(caioCookie);
  await page.goto(`${base}/my-library/mihon/import`);
  await page
    .locator('input[type="file"]')
    .setInputFiles({ name: 'app.tachibk', mimeType: 'application/octet-stream', buffer: mihonBackup() });
  await page.getByRole('button', { name: 'Analisar backup', exact: true }).click();
  await page.getByRole('heading', { name: 'Revisão das obras', exact: true }).waitFor({ timeout: 30_000 });
  await page.getByRole('button', { name: 'Escolher a obra de destino de Fora do catálogo', exact: true }).click();
  const sourceFilter = page.getByLabel('Fonte', { exact: true });

  await sourceFilter.locator(`option[value="${WORK.sourceId}"]`).waitFor({ state: 'attached' });
  assert.equal(await sourceFilter.inputValue(), WORK.sourceId, 'the personal picker starts at the original source');
  await page.getByLabel('Buscar na Biblioteca do servidor').fill('Wire');
  const scopedSearch = page.waitForResponse((response) => {
    const url = new URL(response.url());

    return url.pathname === '/api/mihon/personal/catalog' && url.searchParams.get('source') === WORK.sourceId;
  });

  await page.getByRole('button', { name: 'Buscar', exact: true }).click();
  assert.equal((await scopedSearch).status(), 200);
  const use = (title) => page.getByRole('button', { name: `Usar ${title} como destino`, exact: true });

  await page.getByText('1 item(ns) ocultado(s) pelo filtro NSFW').waitFor();
  assert.equal(await use('Wire regular').count(), 0, 'works from other sources are excluded');
  await sourceFilter.selectOption('');
  await page.getByRole('button', { name: 'Buscar', exact: true }).click();
  await use('Wire regular').waitFor();
  assert.equal(await use('Wire round trip').count(), 0, 'the NSFW suggestion is hidden');
  await page.getByText('1 item(ns) ocultado(s) pelo filtro NSFW').waitFor();
  await page.screenshot({ path: path.join(artifacts, 'mihon-picker.png'), fullPage: true });
  await flipNsfw();
  await use('Wire round trip').waitFor();
  await flipNsfw();
  await use('Wire round trip').waitFor({ state: 'detached' });
  await page.getByText('Fora do catálogo', { exact: true }).first().waitFor();
  await page.close();

  // The batch work of the chapter import review: the chosen NSFW work stays while the switch hides it.
  page = await open(biaCookie);
  await page.goto(`${base}/import/chapters`);
  const image = await readFile(path.join(project, 'packages/extractor-runner/test/fixtures/tall.png'));

  await page
    .locator('input[type="file"][accept=".cbz,.zip"]')
    .setInputFiles({ name: 'Wire 1.cbz', mimeType: 'application/zip', buffer: zip([['001.png', image]]) });
  await page.getByRole('button', { name: 'Analisar arquivos', exact: true }).click();
  const batch = page.getByLabel('Obra para os itens selecionados');

  await batch.waitFor({ timeout: 30_000 });
  const hiddenOption = (title) => batch.locator('option', { hasText: title }).evaluate((option) => option.hidden);

  assert.equal(await hiddenOption('Wire round trip'), true, 'the NSFW work is hidden among the suggestions');
  assert.equal(await hiddenOption('Wire regular'), false);
  await flipNsfw();
  assert.equal(await hiddenOption('Wire round trip'), false);
  await batch.selectOption({ label: 'Wire round trip' });
  await flipNsfw();
  assert.equal(await hiddenOption('Wire round trip'), false, 'the chosen work stays visible');
  assert.equal(await batch.inputValue(), libraryId, 'the choice is kept');
  assert.equal((await page.getByText('Wire 1.cbz', { exact: false }).count()) > 0, true, 'the items stay listed');
  await page.screenshot({ path: path.join(artifacts, 'import-review.png'), fullPage: true });

  // The library migration of the regular work: the NSFW result of the target source is hidden, and a
  // selected result stays.
  await page.goto(`${base}/manga/pt.regular/mh-regular`);
  await page.getByRole('button', { name: 'Mais ações', exact: true }).click();
  await page.getByRole('menuitem', { name: 'Migrar fonte' }).click();
  await page.getByLabel('Título para buscar').fill('Wire');
  await page.getByRole('button', { name: 'Buscar nas fontes instaladas' }).click();
  const select = page.getByRole('button', { name: 'Selecionar Wire round trip', exact: true });

  await page.getByText('Nenhum resultado nesta fonte.').waitFor({ timeout: 30_000 });
  assert.equal(await select.count(), 0, 'the NSFW result is hidden');
  await flipNsfw();
  await select.click();
  await flipNsfw();
  await select.waitFor();
  await page.screenshot({ path: path.join(artifacts, 'migration.png'), fullPage: true });
  await page.close();

  // 4.7: the server settings section; the dangerous confirmation starts on reject, rejecting changes nothing.
  page = await open(adminCookie);
  await page.goto(`${base}/settings?page=library`);
  await toggle('Propagar NSFW da fonte').waitFor();
  assert.equal(await toggle('Propagar NSFW da fonte').isChecked(), true);
  await page.getByRole('button', { name: 'Desativar NSFW de todas as obras atuais' }).click();
  const dialog = page.getByRole('alertdialog', { name: 'Desativar NSFW de todas as obras?' });

  await dialog.waitFor();
  const opened = Date.now();

  while ((await page.evaluate(() => document.activeElement?.textContent?.trim())) !== 'Manter classificações') {
    assert.ok(Date.now() - opened < 5_000, 'focus starts on reject');
    await delay(100);
  }

  await page.screenshot({ path: path.join(artifacts, 'disable-all-confirmation.png') });
  await page.getByRole('button', { name: 'Manter classificações' }).click();
  await dialog.waitFor({ state: 'hidden' });
  assert.equal((await admin(`/api/library/entries/${libraryId}`)).body.manga.nsfwClassification, 'YES', 'rejecting changes nothing');
  await page.getByRole('button', { name: 'Desativar NSFW de todas as obras atuais' }).click();
  await page.getByRole('button', { name: 'Desativar NSFW', exact: true }).click();
  await page.getByText('1 obra(s) classificada(s) como Não.').waitFor();
  assert.equal((await admin(`/api/library/entries/${libraryId}`)).body.manga.nsfwClassification, 'NO');
  await page.close();

  // Both languages: the switch and the settings section in English.
  page = await open(adminCookie, 'en-US');
  assert.equal((await admin('/api/me/language', { method: 'PUT', body: '{"language":"en-us"}' })).status, 200);
  await page.goto(`${base}/server-library`);
  await nsfwFilter().getByRole('button', { name: 'Hide', exact: true }).waitFor();
  await page.goto(`${base}/settings?page=library`);
  await toggle('Propagate NSFW from the source').waitFor();
  await page.getByRole('button', { name: 'Disable NSFW on all current works' }).waitFor();
  await page.close();

  assert.deepEqual(errors, [], 'no page errors');
  console.log('NSFW UI: all scenarios passed');
} catch (error) {
  await page?.screenshot({ path: path.join(artifacts, 'failure.png') }).catch(() => {});

  throw error;
} finally {
  await browser?.close();

  for (const child of children) {
    child.kill();
  }

  await delay(500);
  await rm(owned, { recursive: true, force: true, maxRetries: 5 }).catch(() => {});
}
