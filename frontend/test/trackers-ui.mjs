/* global document -- evaluated only inside the test browser. */
// Trackers against the real application, a fixture runner and two simulated trackers (MyAnimeList
// over OAuth, Kitsu over its password grant): connecting in Preferências, linking through the
// dialog, synchronizing on open, partial reading kept local, resuming in another browser, sends
// after reading, manual marks, a recoverable tracker failure, a second user and both languages.
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { existsSync } from 'node:fs';
import { mkdir, mkdtemp, rm, writeFile } from 'node:fs/promises';
import { createServer as createHttpServer } from 'node:http';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { runnerArguments, storeControlledSource } from './runner-fixture.mjs';
import { fileURLToPath } from 'node:url';
import { chromium } from 'playwright';
import { watchContentSecurity } from './content-security.mjs';

const project = path.resolve(fileURLToPath(new URL('../../', import.meta.url)));
const owned = await mkdtemp(path.join(tmpdir(), 'manga-trackers-'));
const artifacts = path.join(project, '.build/trackers-ui');
const token = randomBytes(32).toString('hex');
const children = [];
const delay = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const launch = (command, args, env = {}) => {
  const child = spawn(command, args, {
    cwd: project,
    env: { ...process.env, ...env },
    windowsHide: true,
    stdio: ['ignore', 'pipe', 'pipe'],
  });

  children.push(child);

  return child;
};
const freePort = async () => {
  const server = createServer();

  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const { port } = server.address();

  await new Promise((resolve) => server.close(resolve));

  return port;
};
/** Polls [read] until [accept] holds, failing after [timeout]. */
const until = async (read, accept, message, timeout = 15_000) => {
  const deadline = Date.now() + timeout;
  let value;

  while (!accept((value = await read()))) {
    assert.ok(Date.now() < deadline, `${message}: ${JSON.stringify(value)}`);
    await delay(100);
  }

  return value;
};
const WORK = { sourceId: 'test.kotlin', mangaId: '9007199254740993' };
const chapterPath = (number) => `/read/${WORK.sourceId}/${WORK.mangaId}/chapter-${number}`;
const KITSU_PASSWORD = 'kitsu-secret';

// Simulated trackers. Each account keeps its own list; `down` makes Kitsu answer 503.
const mal = new Map();
const kitsu = new Map();
const trackerState = { nextMalAccount: 'ana-mal', malRefused: false, kitsuDown: false, seenPasswords: [] };
const kitsuIds = new Map();
const read = async (request) => {
  const chunks = [];

  for await (const chunk of request) {
    chunks.push(chunk);
  }

  return Buffer.concat(chunks).toString('utf8');
};
const json = (response, status, body) => {
  response.writeHead(status, { 'Content-Type': 'application/json' });
  response.end(body === undefined ? '' : JSON.stringify(body));
};
const bearer = (request, prefix) => {
  const value = request.headers.authorization ?? '';

  return value.startsWith(`Bearer ${prefix}`) ? value.slice(`Bearer ${prefix}`.length) : null;
};
const malStatus = (entry) => ({ status: entry.status, num_chapters_read: entry.read, score: 0, is_rereading: false });
const kitsuEntry = (account, entry) => ({
  id: `9${kitsuIds.get(account)}`,
  type: 'libraryEntries',
  attributes: { status: entry.status, progress: entry.read, ratingTwenty: null, reconsuming: false, startedAt: null, finishedAt: null },
});
const trackers = createHttpServer(async (request, response) => {
  const url = new URL(request.url, 'http://trackers.invalid');
  const body = await read(request);
  const form = new URLSearchParams(body);
  const route = `${request.method} ${url.pathname}`;

  try {
    if (url.pathname.startsWith('/mal/')) {
      if (route === 'GET /mal/v1/oauth2/authorize') {
        if (trackerState.malRefused) {
          response.setHeader('WWW-Authenticate', 'Basic realm="OAuth"');

          return json(response, 401, { error: 'invalid_client' });
        }

        const back = new URL(url.searchParams.get('redirect_uri'));

        back.searchParams.set('code', `code-${trackerState.nextMalAccount}`);
        back.searchParams.set('state', url.searchParams.get('state'));
        response.writeHead(302, { Location: back.href });

        return response.end();
      }

      if (route === 'POST /mal/v1/oauth2/token') {
        const account = form.get('code')?.replace('code-', '') ?? form.get('refresh_token')?.replace('refresh-', '');

        return json(response, 200, {
          token_type: 'Bearer',
          expires_in: 3600,
          access_token: `mal-${account}`,
          refresh_token: `refresh-${account}`,
        });
      }

      const account = bearer(request, 'mal-');

      if (!account) {
        return json(response, 401, { error: 'invalid_token' });
      }

      if (route === 'GET /mal/v2/users/@me') {
        return json(response, 200, { id: account.length * 1000 + account.charCodeAt(0), name: account });
      }

      if (route === 'GET /mal/v2/manga') {
        return json(response, 200, { data: [{ node: { id: 77, title: 'Wire round trip (MAL)', media_type: 'manga', num_chapters: 3 } }] });
      }

      if (route === 'GET /mal/v2/manga/77') {
        const entry = mal.get(account);

        return json(response, 200, { id: 77, num_chapters: 3, ...(entry ? { my_list_status: malStatus(entry) } : {}) });
      }

      if (route === 'PUT /mal/v2/manga/77/my_list_status') {
        const entry = { status: form.get('status') ?? mal.get(account)?.status ?? 'reading', read: Number(form.get('num_chapters_read')) };

        mal.set(account, entry);

        return json(response, 200, malStatus(entry));
      }
    }

    if (url.pathname.startsWith('/kitsu/')) {
      if (trackerState.kitsuDown) {
        return json(response, 503, { errors: [{ status: '503' }] });
      }

      if (route === 'POST /kitsu/api/oauth/token') {
        if (form.get('grant_type') === 'password') {
          trackerState.seenPasswords.push(form.get('password'));

          if (form.get('password') !== KITSU_PASSWORD) {
            return json(response, 400, { error: 'invalid_grant' });
          }

          const account = form.get('username');

          kitsuIds.set(account, kitsuIds.get(account) ?? String(500 + kitsuIds.size));

          return json(response, 200, { access_token: `kitsu-${account}`, refresh_token: `kr-${account}`, expires_in: 2592000 });
        }

        const account = form.get('refresh_token')?.replace('kr-', '');

        return json(response, 200, { access_token: `kitsu-${account}`, refresh_token: `kr-${account}`, expires_in: 2592000 });
      }

      const account = bearer(request, 'kitsu-');

      if (!account) {
        return json(response, 401, { errors: [{ status: '401' }] });
      }

      if (route === 'GET /kitsu/api/edge/users') {
        return json(response, 200, { data: [{ id: kitsuIds.get(account), type: 'users', attributes: { name: account.split('@')[0] } }] });
      }

      if (route === 'GET /kitsu/api/edge/manga') {
        return json(response, 200, {
          data: [
            {
              id: '13',
              type: 'manga',
              attributes: { slug: 'wire', canonicalTitle: 'Wire round trip (Kitsu)', subtype: 'manga', chapterCount: 3 },
            },
          ],
        });
      }

      if (route === 'GET /kitsu/api/edge/manga/13') {
        return json(response, 200, { data: { id: '13', type: 'manga', attributes: { chapterCount: 3 } } });
      }

      if (route === 'GET /kitsu/api/edge/library-entries') {
        const entry = kitsu.get(account);

        return json(response, 200, {
          data: entry ? [kitsuEntry(account, entry)] : [],
          included: [{ id: '13', type: 'manga', attributes: { chapterCount: 3 } }],
        });
      }

      if (route === 'POST /kitsu/api/edge/library-entries' || route.startsWith('PATCH /kitsu/api/edge/library-entries/')) {
        const attributes = JSON.parse(body).data.attributes;
        const entry = { status: attributes.status ?? kitsu.get(account)?.status ?? 'current', read: attributes.progress };

        kitsu.set(account, entry);

        return json(response, 200, { data: kitsuEntry(account, entry) });
      }
    }

    json(response, 404, { error: 'not_found', route });
  } catch (error) {
    json(response, 500, { error: String(error) });
  }
});

await new Promise((resolve) => trackers.listen(0, '127.0.0.1', resolve));
const trackersBase = `http://127.0.0.1:${trackers.address().port}`;
let browser;

await mkdir(artifacts, { recursive: true });
const headers = path.join(owned, 'business/distribution-credentials');

await mkdir(headers, { recursive: true });
await writeFile(path.join(headers, 'headers.json'), JSON.stringify({ version: 1, migrationComplete: true, entries: {} }));

try {
  const controlPath = path.join(owned, 'source-control.json');

  await writeFile(controlPath, JSON.stringify({ pageCount: 4, readerImages: true, chapterCount: 3 }));
  await storeControlledSource(project, path.join(owned, 'business'), { control: controlPath });
  const port = await freePort();
  const base = `http://127.0.0.1:${port}`;
  const java = process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME, 'bin', process.platform === 'win32' ? 'java.exe' : 'java') : 'java';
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
    '--manga.tracker-sync-delay-ms=300',
    `--manga.public-url=${base}`,
    `--manga.trackers.myanimelist.auth-base=${trackersBase}/mal/v1/oauth2`,
    `--manga.trackers.myanimelist.api-base=${trackersBase}/mal/v2`,
    `--manga.trackers.kitsu.api-base=${trackersBase}/kitsu/api/edge`,
    `--manga.trackers.kitsu.token-url=${trackersBase}/kitsu/api/oauth/token`,
    '--manga.sqlite.migration-locations=classpath:db/migration,filesystem:' +
      path.join(project, 'backend/server/src/test/resources/db/ui-smoke').replaceAll('\\', '/'),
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

  /** Calls the API from Node as one user; unsafe methods name this application as their origin. */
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
  const admin = caller(await signIn('/setup', 'admin', 'admin-password'));

  for (const [username, role] of [
    ['ana', 'reader'],
    ['bia', 'curator'],
  ]) {
    assert.equal(
      (await admin('/api/users', { method: 'POST', body: JSON.stringify({ username, password: `${username}-password`, role }) })).status,
      200,
    );
  }

  // The administrator registers the MyAnimeList client; Kitsu needs none.
  assert.equal(
    (
      await admin('/api/settings/trackers/myanimelist', {
        method: 'PUT',
        body: JSON.stringify({ clientId: 'fixture-client', clientSecret: 'fixture-secret', keepSecret: false }),
      })
    ).status,
    200,
  );

  const ana = caller(await signIn('/auth/login', 'ana', 'ana-password'));
  const readerPreferences = await ana('/api/me/reader-preferences', {
    method: 'PUT',
    body: JSON.stringify({ mode: 'paged', direction: 'rtl', doublePage: false, doublePageStart: 1, fit: 'width' }),
  });

  assert.equal(readerPreferences.status, 200);
  const progress = async (as = ana) => (await as(`/api/me/reading-progress?sourceId=${WORK.sourceId}&mangaId=${WORK.mangaId}`)).body;
  const chapterState = async (number, as = ana) =>
    (await progress(as)).chapters.find((chapter) => chapter.chapterId === `chapter-${number}`)?.state;
  const remote = () => ({ mal: mal.get('ana-mal')?.read ?? null, kitsu: kitsu.get('ana@kitsu.invalid')?.read ?? null });

  const chrome = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe';
  const executablePath = process.env.MANGA_BROWSER_EXECUTABLE || (process.platform === 'win32' && existsSync(chrome) ? chrome : undefined);

  browser = await chromium.launch({ headless: true, ...(executablePath ? { executablePath } : {}) });
  const cspViolations = watchContentSecurity(browser);
  const errors = [];
  const open = async (username, locale) => {
    const context = await browser.newContext({ viewport: { width: 1280, height: 900 }, locale });
    const page = await context.newPage();
    const english = locale.startsWith('en');

    page.on('pageerror', (error) => errors.push(`${username}: ${error.message}`));
    await page.goto(`${base}/my-library`);
    await page.getByRole('heading', { name: english ? 'Sign in' : 'Entrar', exact: true }).waitFor();
    await page.getByLabel(english ? 'Username' : 'Nome de usuário', { exact: true }).fill(username);
    await page.locator('#login-password').fill(`${username}-password`);
    await page.getByRole('button', { name: english ? 'Sign in' : 'Entrar', exact: true }).click();
    await page.waitForURL((url) => url.pathname === '/my-library');

    return { context, page };
  };
  const loadedScreen = (page) =>
    page.waitForFunction(() => {
      const images = [...document.querySelectorAll('app-paged-viewer .stage img')];

      return images.length > 0 && images.every((image) => image.complete && image.naturalWidth > 0);
    });
  /** Opens the work from the library, which synchronizes the connections that ask for it. */
  const openFromLibrary = async (page) => {
    await page.goto(`${base}/my-library`);
    await page
      .getByRole('article', { name: 'Wire round trip' })
      .getByRole('link', { name: /Wire round trip/ })
      .click();
    await page.locator('.manga-details h2').first().waitFor();
  };

  // A curator puts the work in the library, where synchronizing on open applies.
  const curator = await open('bia', 'pt-BR');

  await curator.page.goto(`${base}/search`);
  await curator.page.getByLabel('Buscar mangá').fill('Wire');
  await curator.page.getByRole('button', { name: 'Buscar', exact: true }).click();
  await curator.page
    .getByRole('region', { name: 'Resultados de Kotlin consumer fixture' })
    .getByRole('link', { name: /Wire round trip/ })
    .click();
  const serverLibrary = caller(await signIn('/auth/login', 'bia', 'bia-password'));

  await curator.page.getByRole('button', { name: 'Adicionar à biblioteca do servidor', exact: true }).click();
  await until(
    async () => (await serverLibrary('/api/library')).body?.length,
    (count) => count >= 1,
    'the work is in the library',
  );
  const [{ libraryId }] = (await serverLibrary('/api/library')).body;

  for (const account of [ana, serverLibrary]) {
    const added = await account('/api/me/library/entries', { method: 'POST', body: JSON.stringify({ libraryIds: [libraryId] }) });

    assert.equal(added.status, 204);
  }

  // Ana's MyAnimeList list already has two chapters of the work.
  mal.set('ana-mal', { status: 'reading', read: 2 });
  const first = await open('ana', 'pt-BR');
  const preferences = first.page;

  // A redirect URL missing from the service's app is explained here, without leaving for its password prompt.
  trackerState.malRefused = true;
  await preferences.goto(`${base}/preferences?page=trackers`);
  await preferences.getByRole('button', { name: 'Conectar MyAnimeList', exact: true }).click();
  await preferences
    .getByRole('alert')
    .filter({ hasText: `${base}/trackers/callback/myanimelist` })
    .waitFor();
  assert.equal(new URL(preferences.url()).pathname, '/preferences');
  await preferences.screenshot({ path: path.join(artifacts, 'redirect-refused.png'), fullPage: true });
  trackerState.malRefused = false;

  // Connecting MyAnimeList leaves for the service and comes back through the callback page.
  await preferences.getByRole('button', { name: 'Conectar MyAnimeList', exact: true }).click();
  await preferences.getByText('MyAnimeList conectado.', { exact: true }).waitFor();
  const malConnection = (await ana('/api/me/trackers')).body.connections.find((connection) => connection.provider === 'myanimelist');

  assert.equal(malConnection.accountName, 'ana-mal');
  assert.equal(malConnection.sendOnRead, true, 'sending after reading starts enabled');
  assert.equal(malConnection.syncOnOpen, false, 'synchronizing on open starts disabled');
  // Each connection is a collapsed panel; synchronizing on open is turned on in its panel and
  // written only by the page's "Salvar".
  await preferences.getByRole('button', { name: /MyAnimeList · ana-mal/ }).click();
  await preferences.locator(`label[for="sync-${malConnection.id}"]`).click();
  // The whole library synchronization starts off and its period is part of the same draft.
  assert.equal(malConnection.librarySync, 'off', 'synchronizing the whole library starts off');
  await preferences.getByRole('combobox', { name: 'Sincronizar toda a biblioteca' }).click();
  await preferences.getByRole('option', { name: 'A cada 24 horas', exact: true }).click();
  assert.equal((await ana('/api/me/trackers')).body.connections.find((connection) => connection.id === malConnection.id).syncOnOpen, false);
  await preferences.getByRole('button', { name: 'Salvar', exact: true }).click();
  await preferences.getByText('Preferências salvas.', { exact: true }).waitFor();
  await until(
    async () => (await ana('/api/me/trackers')).body.connections.find((connection) => connection.id === malConnection.id).syncOnOpen,
    (value) => value === true,
    'synchronizing on open is saved',
  );
  assert.equal(
    (await ana('/api/me/trackers')).body.connections.find((connection) => connection.id === malConnection.id).librarySync,
    'every-24-hours',
    'the library synchronization period is saved',
  );
  assert.equal(
    await preferences.getByRole('button', { name: 'Conectar MyAnimeList', exact: true }).isDisabled(),
    true,
    'one connection per tracker',
  );

  // Kitsu signs in with email and password; a wrong password is refused and never kept in the form.
  await preferences.getByRole('button', { name: 'Conectar Kitsu', exact: true }).click();
  await preferences.getByLabel('E-mail', { exact: true }).fill('ana@kitsu.invalid');
  await preferences.locator('#tracker-sign-in-password').fill('wrong');
  await preferences.getByRole('button', { name: 'Conectar', exact: true }).click();
  await preferences.getByRole('alert').filter({ hasText: 'O serviço recusou o acesso.' }).waitFor();
  assert.equal(await preferences.locator('#tracker-sign-in-password').inputValue(), '', 'the password is cleared once sent');
  await preferences.locator('#tracker-sign-in-password').fill(KITSU_PASSWORD);
  await preferences.getByRole('button', { name: 'Conectar', exact: true }).click();
  await preferences.getByRole('button', { name: /Kitsu · ana/ }).waitFor();
  await preferences.screenshot({ path: path.join(artifacts, 'preferences-pt.png'), fullPage: true });

  // Linking through the dialog: the first tab, the editable term and an explicit choice.
  await openFromLibrary(first.page);
  const trackersButton = first.page.getByRole('button', { name: 'Rastreadores', exact: true });

  await trackersButton.click();
  const dialog = first.page.getByRole('dialog', { name: 'Vincular a um rastreador' });

  await dialog.getByRole('tab', { name: 'MyAnimeList · ana-mal', exact: true }).waitFor();
  assert.equal(await dialog.getByLabel('Termo de busca').inputValue(), 'Wire round trip', 'the work title starts the search');
  await dialog.getByRole('button', { name: 'Buscar', exact: true }).click();
  await dialog.getByRole('button', { name: 'Vincular a Wire round trip (MAL)', exact: true }).click();
  // Linked with synchronization on open: the two remote chapters are read here at once, no reload.
  await until(
    async () => [await chapterState(1), await chapterState(2), await chapterState(3)],
    (states) => states[0] === 'read' && states[1] === 'read' && states[2] === undefined,
    'linking imports the remote progress',
  );
  await until(
    () => first.page.locator('.chapter-row.read').count(),
    (count) => count === 2,
    'the chapter list shows the imported chapters',
  );

  // Kitsu has nothing yet: the dialog offers the local count, unsaved until Salvar.
  await dialog.getByRole('tab', { name: /Kitsu · ana/ }).click();
  await dialog.getByRole('button', { name: 'Buscar', exact: true }).click();
  await dialog.getByRole('button', { name: 'Vincular a Wire round trip (Kitsu)', exact: true }).click();
  await dialog
    .getByText('Preenchido com a sua leitura aqui (capítulo 2). Ainda não foi salvo no Kitsu: clique em Salvar para enviar.')
    .waitFor();
  assert.equal(remote().kitsu, null, 'nothing is sent before Salvar');
  await first.page.getByRole('button', { name: 'Salvar', exact: true }).click();
  await until(remote, (value) => value.kitsu === 2, 'the entry is saved to Kitsu');
  await first.page.screenshot({ path: path.join(artifacts, 'dialog-kitsu-pt.png'), fullPage: true });
  await first.page.getByRole('button', { name: 'Fechar', exact: true }).click();
  await until(
    () => first.page.evaluate(() => document.activeElement?.textContent?.trim()),
    (text) => text?.startsWith('Rastreadores'),
    'focus returns to the opener',
  );

  // Partial reading stays local.
  await first.page.goto(`${base}${chapterPath(3)}`);
  await loadedScreen(first.page);
  await first.page.keyboard.press('ArrowLeft');
  await loadedScreen(first.page);
  await first.page.keyboard.press('ArrowLeft');
  await first.page.getByRole('img', { name: 'Imagem 3 de 4', exact: true }).waitFor();
  await until(
    () => chapterState(3),
    (state) => state === 'reading',
    'the position is saved',
  );
  await delay(1_500);
  assert.deepEqual(remote(), { mal: 2, kitsu: 2 }, 'a partial chapter is never sent');

  // The same user resumes in another browser, in English, and finishing the chapter sends it.
  const second = await open('ana', 'en-US');

  await second.page.goto(`${base}${chapterPath(3)}`);
  await second.page.getByRole('img', { name: 'Image 3 of 4', exact: true }).waitFor();
  await loadedScreen(second.page);
  await second.page.keyboard.press('ArrowLeft');
  await second.page.getByRole('img', { name: 'Image 4 of 4', exact: true }).waitFor();
  await until(
    () => chapterState(3),
    (state) => state === 'read',
    'the last screen completes the chapter',
  );
  await until(remote, (value) => value.mal === 3 && value.kitsu === 3, 'both trackers receive the completion');

  // A manual unread mark of the counter's last chapter lowers both trackers.
  await openFromLibrary(second.page);
  await second.page.getByRole('button', { name: 'Trackers, links: 2', exact: true }).waitFor();
  await second.page.getByRole('button', { name: 'Mark 3 as unread', exact: true }).click();
  await until(remote, (value) => value.mal === 2 && value.kitsu === 2, 'the manual mark lowers the counters');

  // Kitsu goes down: MyAnimeList still receives the manual mark, local progress is kept and the
  // failed synchronization on open is shown; once Kitsu answers again, opening the work catches up.
  const kitsuConnection = (await ana('/api/me/trackers')).body.connections.find((connection) => connection.provider === 'kitsu');

  assert.equal(
    (
      await ana(`/api/me/trackers/connections/${kitsuConnection.id}`, {
        method: 'PUT',
        body: JSON.stringify({ sendOnRead: true, syncOnOpen: true }),
      })
    ).status,
    200,
  );
  trackerState.kitsuDown = true;
  await second.page.getByRole('button', { name: 'Mark 3 as read', exact: true }).click();
  await until(remote, (value) => value.mal === 3, 'the other tracker is not held back');
  assert.equal(remote().kitsu, 2);
  await openFromLibrary(second.page);
  await second.page
    .getByText('The last exchange with Kitsu failed: The service did not answer. Try again later.', { exact: true })
    .waitFor();
  assert.equal(await chapterState(3), 'read', 'local progress is kept');
  await second.page.screenshot({ path: path.join(artifacts, 'details-failure-en.png'), fullPage: true });
  trackerState.kitsuDown = false;
  await openFromLibrary(second.page);
  await until(remote, (value) => value.kitsu === 3, 'Kitsu catches up on open');
  await until(
    () => second.page.getByText(/The last exchange with Kitsu failed/).count(),
    (count) => count === 0,
    'the failure notice goes away',
  );

  // The second user has her own (empty) trackers and progress and cannot reach Ana's.
  const bia = caller(await signIn('/auth/login', 'bia', 'bia-password'));

  // The trackers page opens from its own address.
  await curator.page.goto(`${base}/preferences?page=trackers`);
  await curator.page.getByText('Nenhum rastreador conectado ainda.', { exact: true }).waitFor();
  await openFromLibrary(curator.page);
  await curator.page.getByRole('button', { name: 'Rastreadores', exact: true }).click();
  await curator.page.getByText('Conecte uma conta de rastreador em Preferências para vincular esta obra.', { exact: true }).waitFor();
  assert.equal((await bia(`/api/me/trackers/connections/${malConnection.id}/test`, { method: 'POST', body: '{}' })).status, 404);
  assert.deepEqual((await bia(`/api/me/tracker-links?sourceId=${WORK.sourceId}&mangaId=${WORK.mangaId}`)).body.links, []);
  assert.equal(await chapterState(1, bia), undefined, 'progress is per user');

  // Passwords reach only the tracker, and never the logs.
  assert.deepEqual(trackerState.seenPasswords, ['wrong', KITSU_PASSWORD]);
  assert.ok(!logs.includes(KITSU_PASSWORD) && !logs.includes('fixture-secret'), 'no secret in the logs');
  assert.deepEqual(errors, []);
  assert.deepEqual(cspViolations, [], 'content security policy violations');
  console.log('Trackers UI: passed');
} finally {
  await browser?.close();

  for (const child of children) {
    child.kill();
  }

  trackers.close();
  await delay(300);
  await rm(owned, { recursive: true, force: true }).catch(() => undefined);
}
