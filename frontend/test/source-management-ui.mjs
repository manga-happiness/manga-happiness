/* global document, window -- evaluated in the disposable test browser. */
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { existsSync } from 'node:fs';
import { mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { createInterface } from 'node:readline';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { chromium } from 'playwright';
import { watchContentSecurity } from './content-security.mjs';
import { launchBackend } from './runner-fixture.mjs';

const project = fileURLToPath(new URL('../../', import.meta.url));
const owned = await mkdtemp(path.join(tmpdir(), 'manga-source-ui-'));
const artifacts = path.join(project, '.build/source-management-ui');

await mkdir(artifacts, { recursive: true });
const repositoryToken = 'controlled-repository-access-' + randomBytes(16).toString('hex');
const authorizationValue = 'Basic ' + Buffer.from('reader:' + repositoryToken).toString('base64');
const repositoryHeaders = [
  { name: 'X-Api-Key', value: repositoryToken },
  { name: 'Authorization', value: authorizationValue },
];
const children = [];
const backends = [];
const delay = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const launch = (command, args, env = {}) => {
  const child = spawn(command, args, {
    cwd: project,
    env: { ...process.env, ...env },
    windowsHide: true,
    stdio: ['pipe', 'pipe', 'pipe'],
  });

  children.push(child);

  return child;
};
const free = createServer();

await new Promise((resolve) => free.listen(0, '127.0.0.1', resolve));
const port = free.address().port;

await new Promise((resolve) => free.close(resolve));
const base = `http://127.0.0.1:${port}`;
let browser;
let page;
let backend;
let distributionLogs = '';
const diagnostics = () => [distributionLogs, ...backends.map((instance) => instance.logs)].join('\n');
const control = path.join(owned, 'control.json');
const imageGate = path.join(owned, 'hold-images');
const publish = (version = '1.0.0', extra = {}) =>
  writeFile(
    control,
    JSON.stringify({
      sources: [
        { id: 'test.package', version },
        { id: 'second.source', version: '1.0.0' },
      ],
      ...extra,
    }),
  );
/** Session of the administrator created on first run; every API call and the browser use it. */
let session = { name: 'manga_session', value: '' };
const api = async (route, method = 'GET', body, expected = 200) => {
  const response = await fetch(base + '/api' + route, {
    method,
    headers: { 'Content-Type': 'application/json', Cookie: `${session.name}=${session.value}` },
    ...(body === undefined ? {} : { body: JSON.stringify(body) }),
  });
  const text = await response.text();

  if (Array.isArray(expected)) {
    assert.ok(expected.includes(response.status), `${route}: ${response.status} ${text}`);
  } else {
    assert.equal(response.status, expected, `${route}: ${text}`);
  }

  assert.ok(!text.includes('source-session-secret') && !text.includes(repositoryToken) && !text.includes(authorizationValue));

  return text ? JSON.parse(text) : null;
};
const until = async (test, label, timeout = 30_000) => {
  const deadline = Date.now() + timeout;

  while (Date.now() < deadline) {
    const result = await test();

    if (result) {
      return result;
    }

    await delay(100);
  }

  throw new Error(`Timed out: ${label}\n${diagnostics()}`);
};
const submitPaused = async (body) => {
  await writeFile(imageGate, '');

  try {
    const jobs = await api('/downloads', 'POST', body);
    const route = '/downloads/' + jobs[0].id;

    await until(async () => {
      const result = await api(route + '/pause', 'POST', undefined, [200, 409]);

      if (result.code === 'STALE_JOB') return false;

      assert.equal(result.status, 'PAUSED', JSON.stringify(result));

      return true;
    }, 'pause newly admitted download');

    return jobs;
  } finally {
    await rm(imageGate, { force: true });
  }
};
const operation = (id, phase = 'SUCCEEDED') =>
  until(
    async () => {
      const value = await api('/source-operations/' + id);

      if (value.phase === phase) {
        return value;
      }

      if (['FAILED', 'CANCELLED'].includes(value.phase)) {
        throw new Error(JSON.stringify(value));
      }
    },
    id + ':' + phase,
  );
const stop = async (child) => {
  if (!child || child.exitCode !== null || child.signalCode !== null) {
    return;
  }

  child.kill();
  await Promise.race([new Promise((resolve) => child.once('exit', resolve)), delay(5000)]);

  if (child.exitCode === null && child.signalCode === null) {
    child.kill('SIGKILL');
  }
};

try {
  await publish();
  const distribution = launch(process.execPath, ['packages/extractor-runner/test/kotlin-packages-fixture.mjs'], {
    MANGA_PACKAGE_CONTROL: control,
    MANGA_PACKAGE_IMAGES: 'true',
    MANGA_PACKAGE_IMAGE_GATE: imageGate,
    MANGA_REPOSITORY_TEST_TOKEN: repositoryToken,
    MANGA_REPOSITORY_TEST_HEADER: 'x-api-key',
    MANGA_REPOSITORY_TEST_BASIC_AUTH: authorizationValue,
  });

  distribution.stderr.on('data', (data) => {
    distributionLogs = (distributionLogs + data).slice(-20_000);
  });
  const lines = createInterface({ input: distribution.stdout });
  const startup = await new Promise((resolve, reject) => {
    lines.once('line', (line) => {
      try {
        resolve(JSON.parse(line));
      } catch (error) {
        reject(error);
      }
    });
    distribution.once('error', reject);
  });
  const start = async () => {
    backend = launchBackend(project, owned, port, [
      '--manga.allow-local-distribution=true',
      `--manga.distribution-file-root=${owned}`,
      // The schedule is looked at right after it is saved instead of within a minute.
      '--manga.repository-refresh-delay-ms=500',
      `--manga.sqlite.migration-locations=classpath:db/migration,filesystem:${path
        .join(project, 'backend/server/src/test/resources/db/ui-source-updates')
        .replaceAll('\\', '/')}`,
    ]);
    backends.push(backend);
    children.push(backend.child);
    await backend.waitUntilReady();
  };

  await start();
  const setup = await fetch(base + '/api/setup', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: 'admin', password: 'admin-password' }),
  });

  assert.equal(setup.status, 200, await setup.text());
  session = {
    name: 'manga_session',
    value: /manga_session=([^;]+)/.exec(setup.headers.get('set-cookie'))[1],
  };
  browser = await chromium.launch({
    headless: true,
    ...(process.env.MANGA_BROWSER_EXECUTABLE
      ? { executablePath: process.env.MANGA_BROWSER_EXECUTABLE }
      : process.platform === 'win32' && existsSync('C:/Program Files/Google/Chrome/Application/chrome.exe')
        ? { executablePath: 'C:/Program Files/Google/Chrome/Application/chrome.exe' }
        : {}),
  });
  const cspViolations = watchContentSecurity(browser);
  const context = await browser.newContext({
    locale: 'pt-BR',
    viewport: { width: 1440, height: 1000 },
  });

  await context.addCookies([{ ...session, url: base, httpOnly: true, sameSite: 'Strict' }]);
  page = await context.newPage();
  await page.addInitScript(() => {
    window.sourceManagementEventCount = 0;
    const NativeEventSource = window.EventSource;

    window.EventSource = class extends NativeEventSource {
      constructor(...args) {
        super(...args);
        this.addEventListener('source-management', () => window.sourceManagementEventCount++);
      }
    };
  });
  const metadataRequests = [];

  page.on('request', (request) => {
    if (
      request.method() === 'GET' &&
      /^\/api\/(source-repositories|source-installations|source-operations|source-catalog)$/.test(new URL(request.url()).pathname)
    ) {
      metadataRequests.push(request.url());
    }
  });
  const assertIdle = async (label) => {
    await delay(1500);
    const before = metadataRequests.length;

    await delay(2300);
    assert.equal(metadataRequests.length, before, label);
  };
  const errors = [];

  page.on('pageerror', (error) => errors.push(error.message));
  assert.deepEqual(await api('/source-repositories'), []);
  assert.deepEqual(await api('/source-installations'), []);
  await page.goto(base + '/sources');
  await page
    .getByText('sourceManager.noRepositories', { exact: true })
    .count()
    .then((count) => assert.equal(count, 0));
  const pt = JSON.parse(await readFile(path.join(project, 'frontend/src/i18n/pt-br.json'), 'utf8'));
  const en = JSON.parse(await readFile(path.join(project, 'frontend/src/i18n/en-us.json'), 'utf8'));

  await page.waitForURL(base + '/sources/repositories');
  await page.getByText(pt.sourceManager.noRepositories, { exact: true }).waitFor();
  const disabledSources = page
    .getByRole('navigation', { name: pt.sourceManager.tabsNavigation, exact: true })
    .getByRole('link', { name: pt.sourceManager.tabSources, exact: true });

  assert.equal(await disabledSources.getAttribute('aria-disabled'), 'true');
  assert.equal(await disabledSources.getAttribute('href'), null);
  const firstTab = page.getByRole('navigation', { name: pt.sourceManager.tabsNavigation, exact: true }).getByRole('link').first();

  assert.equal(await firstTab.textContent().then((name) => name.trim()), pt.sourceManager.tabSearch);
  assert.equal(await firstTab.getAttribute('aria-disabled'), 'true');
  await page.getByText(pt.sourceManager.searchNeedsInstallation, { exact: true }).waitFor();
  await page.reload();
  await page.getByText(pt.sourceManager.noRepositories, { exact: true }).waitFor();
  assert.equal(await page.locator('#installations-heading').count(), 0);
  assert.equal(await page.locator('.source-card').count(), 0);
  assert.deepEqual(await api('/sources'), []);
  assert.equal(await page.locator('.repository-form .repository-header-row').count(), 0);
  await until(() => page.evaluate(() => window.sourceManagementEventCount > 0), 'initial source SSE');
  await assertIdle('no periodic metadata requests with zero repositories');
  await page.getByLabel(pt.sourceManager.url, { exact: true }).fill(startup.indexUrl);
  const fillHeaders = async (editor, headers) => {
    while ((await editor.locator('.repository-header-row').count()) < headers.length) {
      const count = await editor.locator('.repository-header-row').count();

      await editor.getByRole('button', { name: pt.sourceManager.addHeader, exact: true }).click();
      await until(async () => (await editor.locator('.repository-header-row').count()) === count + 1, 'header row rendered');
    }

    for (const [i, header] of headers.entries()) {
      await editor.locator('.header-name').nth(i).fill(header.name);
      await editor.locator('.header-value').nth(i).fill(header.value);
    }
  };
  const editor = page.locator('.repository-form app-repository-headers-editor');

  await fillHeaders(editor, repositoryHeaders);
  await until(async () => (await editor.locator('.header-value').first().getAttribute('type')) === 'password', 'header value masked');
  const showHeader = editor.getByRole('button', { name: pt.sourceManager.showHeaderValue, exact: true }).first();
  const hideHeader = editor.getByRole('button', { name: pt.sourceManager.hideHeaderValue, exact: true }).first();

  await showHeader.locator('svg[lucideEye][aria-hidden="true"]').waitFor();
  await showHeader.click();
  await until(async () => (await editor.locator('.header-value').first().getAttribute('type')) === 'text', 'header value revealed');
  assert.equal(await editor.locator('.header-value').first().inputValue(), repositoryToken);
  await hideHeader.locator('svg[lucideEyeOff][aria-hidden="true"]').waitFor();
  await hideHeader.press('Space');
  await until(async () => (await editor.locator('.header-value').first().getAttribute('type')) === 'password', 'header value masked');
  await showHeader.locator('svg[lucideEye][aria-hidden="true"]').waitFor();
  const nameBox = await editor.locator('.header-name').first().boundingBox();
  const valueBox = await editor.locator('.header-value').first().boundingBox();

  assert.ok(Math.abs(nameBox.y - valueBox.y) < 1 && Math.abs(nameBox.height - valueBox.height) < 1, 'header inputs align');
  const registrationButton = page.getByRole('button', {
    name: pt.sourceManager.addRepository,
    exact: true,
  });
  const testButton = page.getByRole('button', {
    name: pt.sourceManager.testRepository,
    exact: true,
  });
  const registerBox = await registrationButton.boundingBox();
  const testBox = await testButton.boundingBox();

  assert.ok(Math.abs(registerBox.y - testBox.y) < 2, 'register and test actions are adjacent');
  const tested = page.waitForResponse((response) => response.url() === base + '/api/source-repositories/test');

  await testButton.click();
  const response = await tested;

  assert.equal(response.status(), 200);
  assert.deepEqual(await response.json(), { extensionCount: 2 });
  await page.getByRole('status').getByText(pt.sourceManager.testRepositorySuccess.replace('{{count}}', '2'), { exact: true }).waitFor();
  assert.deepEqual(await api('/source-repositories'), []);
  assert.deepEqual(await api('/source-installations'), []);
  // The headers file of earlier volumes was imported into encrypted SQLite and deleted.
  assert.equal(existsSync(path.join(owned, 'business/distribution-credentials/headers.json')), false);
  assert.equal(await editor.locator('.header-value').first().inputValue(), repositoryToken);
  await page.getByRole('button', { name: pt.sourceManager.addRepository, exact: true }).click();
  await until(async () => (await api('/source-repositories'))[0]?.status === 'CURRENT', 'private repository registration');
  const privateRepository = (await api('/source-repositories'))[0];
  const authRow = page.locator('[data-repository-id="' + privateRepository.id + '"]');

  assert.equal(privateRepository.authentication, 'HEADERS');
  assert.deepEqual(privateRepository.headerNames, ['X-Api-Key', 'Authorization']);
  assert.equal(await editor.locator('.header-value').count(), 0);
  await authRow.getByRole('heading', { name: 'Controlled source repository', exact: true }).waitFor();
  const indexLink = authRow.getByRole('link', {
    name: pt.sourceManager.openRepositoryIndex.replace('{{name}}', 'Controlled source repository'),
    exact: true,
  });

  assert.equal(await indexLink.getAttribute('href'), `api/source-repositories/${privateRepository.id}/index`);
  assert.equal(await indexLink.getAttribute('target'), '_blank');
  const openedIndex = context.waitForEvent('page');

  await indexLink.click();
  const indexPage = await openedIndex;

  await indexPage.waitForLoadState();
  const indexResponse = await indexPage.request.get(indexPage.url());

  assert.equal(indexResponse.status(), 200);
  const indexDocument = await indexResponse.json();

  assert.equal(indexDocument.name, 'Controlled source repository');
  assert.equal(indexDocument.sources.length, 2);
  assert.ok(!JSON.stringify(indexDocument).includes(repositoryToken));
  await indexPage.close();
  const readHeaders = page.waitForResponse(
    (response) =>
      response.url() === base + '/api/source-repositories/' + privateRepository.id + '/authentication' &&
      response.request().method() === 'GET',
  );

  await authRow.getByRole('button', { name: pt.sourceManager.editRepository, exact: true }).click();
  const headerResponse = await readHeaders;

  assert.equal(headerResponse.status(), 200);
  assert.match(headerResponse.headers()['cache-control'], /no-store/);
  assert.deepEqual((await headerResponse.json()).headers, repositoryHeaders);
  const savedEditor = authRow.locator('app-repository-headers-editor');

  await until(async () => (await savedEditor.locator('.header-value').count()) === 2, 'saved headers loaded');
  assert.equal(await savedEditor.locator('.header-value').first().inputValue(), repositoryToken);
  assert.equal(await savedEditor.locator('.header-value').first().getAttribute('type'), 'password');
  await fillHeaders(savedEditor, [{ name: 'X-Api-Key', value: 'revoked-controlled-key' }, repositoryHeaders[1]]);
  await authRow.getByRole('button', { name: pt.sourceManager.saveRepository, exact: true }).click();
  await until(async () => (await api('/source-repositories'))[0]?.status === 'STALE', 'invalid header retains catalog');
  assert.ok((await api('/source-catalog')).length > 0);
  await authRow.getByRole('button', { name: pt.sourceManager.clearHeaders, exact: true }).click();
  await until(async () => (await api('/source-repositories'))[0]?.authentication === 'NONE', 'headers removal');
  await until(async () => (await savedEditor.locator('.repository-header-row').count()) === 0, 'cleared editor settled');
  await fillHeaders(savedEditor, repositoryHeaders);
  await authRow.getByRole('button', { name: pt.sourceManager.saveRepository, exact: true }).click();
  await until(async () => (await api('/source-repositories'))[0]?.status === 'CURRENT', 'replacement headers');
  assert.equal(await savedEditor.locator('.header-value').count(), 2);
  assert.ok(!(await page.content()).includes(repositoryToken) && !(await page.content()).includes(authorizationValue));
  const editedUrl = startup.indexUrl + '?edited=1';

  await authRow.getByLabel(pt.sourceManager.url, { exact: true }).fill(editedUrl);
  await authRow.getByRole('button', { name: pt.sourceManager.saveRepository, exact: true }).click();
  await until(
    async () => (await api('/source-repositories'))[0]?.url === editedUrl && (await api('/source-repositories'))[0]?.status === 'CURRENT',
    'repository URL edited',
  );
  await until(async () => (await authRow.locator('.repository-card-url').textContent()).trim() === editedUrl, 'card displays edited URL');
  await page
    .getByRole('navigation', { name: pt.sourceManager.tabsNavigation, exact: true })
    .getByRole('link', { name: pt.sourceManager.tabSources, exact: true })
    .click();
  await page.waitForURL(base + '/sources/installed');
  assert.equal(await page.locator('#repository-heading').count(), 0);
  const operationsPanel = page.locator('section[aria-labelledby="source-operations-heading"]');

  assert.equal(await operationsPanel.count(), 0);
  const selectSource = () => page.getByRole('button', { name: pt.sourceManager.openCatalog, exact: true });
  const installDialog = page.getByRole('dialog', { name: pt.sourceManager.catalog, exact: true });

  assert.equal(await page.locator('.source-offer:visible').count(), 0);
  const installationsHeading = page.locator('#installations-heading');
  const emptyNotice = page.getByText(pt.sourceManager.noInstallations, { exact: true });

  await emptyNotice.waitFor();
  const emptyInstallations = await emptyNotice.boundingBox();
  const heading = await installationsHeading.boundingBox();

  assert.ok(emptyInstallations.y + emptyInstallations.height <= heading.y, 'the empty notice appears above installed sources');
  await publish('1.0.0', {
    sources: [
      { id: 'test.package', version: '1.0.0' },
      { id: 'second.source', version: '1.0.0' },
      ...Array.from({ length: 7 }, (_, i) => ({
        id: 'dialog.fixture-' + i,
        version: '1.2.3',
        name: 'Filter fixture ' + i,
        language: i % 2 === 0 ? 'en-US' : 'es-ES',
        nsfw: i === 6,
        capabilities: i === 0 ? { popular: true, latestUpdates: true } : {},
      })),
    ],
  });
  await api('/source-repositories/' + privateRepository.id + '/refresh', 'POST');
  const classified = (await api('/source-catalog')).find((offer) => offer.sourceId === 'dialog.fixture-6');

  assert.equal(classified.nsfw, true);
  assert.equal(classified.manifestVersion, 1);
  assert.equal(typeof classified.capabilities.popular, 'boolean');
  await selectSource().click();
  const nameFilter = installDialog.getByRole('searchbox', { name: pt.sourceManager.filterName });
  const nsfw = installDialog.getByRole('checkbox', { name: pt.sourceManager.includeNsfw });
  const hideInstalled = installDialog.getByRole('checkbox', {
    name: pt.sourceManager.hideInstalled,
    exact: true,
  });
  const next = installDialog.getByRole('button', { name: pt.sourceManager.nextOffers });

  await next.waitFor();
  const dialogSize = await installDialog.evaluate((dialog) => [dialog.offsetWidth, dialog.offsetHeight]);
  const assertDialogSize = async () => {
    assert.deepEqual(await installDialog.evaluate((dialog) => [dialog.offsetWidth, dialog.offsetHeight]), dialogSize);
  };

  assert.equal(await nameFilter.inputValue(), '');
  assert.equal(await nsfw.isChecked(), false);
  assert.equal(await hideInstalled.isChecked(), true);
  assert.equal(await installDialog.getByRole('checkbox', { checked: true }).count(), 1);
  assert.equal(await installDialog.locator('.source-offer').count(), 6);
  const firstPage = await installDialog.locator('.source-offer').evaluateAll((cards) =>
    cards.map((card) => {
      const { x, y } = card.getBoundingClientRect();

      return { x, y };
    }),
  );

  assert.ok(firstPage.every((card, i) => card.x === firstPage[0].x && (!i || card.y > firstPage[i - 1].y)));
  const featured = installDialog.locator('[data-source-id="dialog.fixture-0"]');

  await featured.locator('p-chip').getByText(pt.sourceManager.capabilityPopular, { exact: true }).waitFor();
  assert.deepEqual(
    (await featured.locator('p-chip').allTextContents()).map((text) => text.trim()),
    [pt.sourceManager.capabilityPopular, pt.sourceManager.capabilityLatest],
  );
  assert.match(await featured.locator('.source-identity').innerText(), /dialog\.fixture-0\s*\(Controlled source repository\)/);
  assert.ok(!(await featured.innerText()).includes(startup.indexUrl));

  await next.click();
  await installDialog.getByText(pt.sourceManager.offerPage.replace('{{page}}', '2').replace('{{total}}', '2')).waitFor();
  assert.equal(await installDialog.locator('.source-offer').count(), 2);
  await assertDialogSize();
  await nameFilter.fill('FILTER FIXTURE 6');
  await installDialog.getByText(pt.sourceManager.noMatchingOffers).waitFor();
  await assertDialogSize();
  await nsfw.check();
  await installDialog.getByRole('heading', { name: 'Filter fixture 6' }).waitFor();
  await assertDialogSize();
  await nameFilter.fill('filter fixture');
  await installDialog.getByRole('checkbox', { name: 'en-us', exact: true }).check();
  await until(async () => (await installDialog.locator('.source-offer').count()) === 4, 'one language');
  await installDialog.getByRole('checkbox', { name: 'es-es', exact: true }).check();
  await next.click();
  await until(async () => (await installDialog.locator('.source-offer').count()) === 1, 'multiple languages');
  await page.keyboard.press('Escape');
  await installDialog.waitFor({ state: 'hidden' });
  await publish();
  await api('/source-repositories/' + privateRepository.id + '/refresh', 'POST');
  await selectSource().click();
  await installDialog.waitFor();
  await until(async () => (await nameFilter.inputValue()) === '' && !(await nsfw.isChecked()), 'filters reset on reopening');
  assert.equal(await nameFilter.inputValue(), '');
  assert.equal(await nsfw.isChecked(), false);
  assert.equal(await hideInstalled.isChecked(), true);
  assert.equal(await installDialog.getByRole('checkbox', { checked: true }).count(), 1);
  await until(async () => (await installDialog.locator('.source-offer').count()) === 2, 'original offers restored');
  await installDialog.getByText(pt.sourceManager.manifestVersion, { exact: true }).first().waitFor();
  assert.equal(await installDialog.locator('p-chip').count(), 0);
  await installDialog
    .locator('[data-source-id="test.package"]')
    .getByRole('button', { name: pt.sourceManager.install, exact: true })
    .click();
  await until(async () => (await api('/source-installations')).length === 1, 'first install');
  await installDialog
    .locator('[data-source-id="second.source"]')
    .getByRole('button', { name: pt.sourceManager.install, exact: true })
    .click();
  await until(async () => (await api('/source-installations')).length === 2, 'second install');
  await installDialog.getByRole('button', { name: pt.sourceManager.closeCatalog }).click();
  await until(async () => (await page.locator('.source-card').count()) === 2, 'installed source cards');
  await until(async () => (await api('/sources')).length === 2, 'installed sources loaded');
  await assertIdle('metadata requests stop after installation completes');
  const repository = (await api('/source-repositories'))[0];
  const peer = await api('/source-repositories', 'POST', {
    url: startup.indexUrl + '?peer=2',
    headers: repositoryHeaders,
  });

  await api('/source-repositories/' + peer.id + '/refresh', 'POST');
  const offers = await api('/source-catalog');
  const conflict = offers.find((offer) => offer.repositoryId === peer.id && offer.sourceId === 'test.package');

  await api(
    '/source-installations',
    'POST',
    { offerId: conflict.id, catalogRevision: conflict.catalogRevision, operationId: 'conflict' },
    409,
  );
  await api('/catalog/test.package/search', 'POST', { query: 'Editorial query', forceRefresh: true });
  const saved = await api('/library/test.package/18446744073709551615', 'PUT');
  const id = saved.manga.libraryId;
  const canonical = '/manga/test.package/' + id;

  await page.goto(base + '/manga/obsolete%20source/' + id.replace('-', '%2D'));
  await page.waitForURL(base + canonical);
  await page.goto(base + canonical);
  await page.getByRole('heading', { name: 'Packaged 1.0.0', exact: true }).waitFor();
  const selected = saved.chapters.map((chapter) => chapter.id);

  assert.equal(selected.length, 3);
  const jobs = await api('/downloads', 'POST', {
    sourceId: 'test.package',
    mangaId: saved.manga.id,
    chapterIds: [selected[0]],
    libraryId: id,
    expectedBindingRevision: saved.manga.bindingRevision,
  });
  const completed = await until(async () => {
    const job = await api('/downloads/' + jobs[0].id);

    if (job.status === 'FAILED') {
      throw new Error(JSON.stringify(job));
    }

    return job.status === 'COMPLETED' && job;
  }, 'HTTP image download and processing');

  assert.equal(completed.sourcePageCount, 1);
  assert.ok(completed.outputFileCount > 0);
  const deleteChapter = page.locator('.chapter-row').getByRole('button', { name: /^Deletar .* baixado$/ });
  const deleteTooltip = page.getByRole('tooltip').filter({ hasText: 'Deletar capítulo' });

  await deleteChapter.hover();
  await deleteTooltip.waitFor();
  await page.mouse.move(0, 0);
  await deleteTooltip.waitFor({ state: 'hidden' });
  await deleteChapter.focus();
  await deleteTooltip.waitFor();
  await deleteChapter.blur();
  const pausedJobs = await submitPaused({
    sourceId: 'test.package',
    mangaId: saved.manga.id,
    chapterIds: [selected[1]],
    libraryId: id,
    expectedBindingRevision: saved.manga.bindingRevision,
  });

  await publish('1.1.0', {
    sources: [
      { id: 'test.package', version: '1.1.0' },
      { id: 'second.source', version: '1.1.0' },
    ],
  });
  await api('/source-repositories/' + repository.id + '/refresh', 'POST');
  const updateOffer = (await api('/source-catalog')).find(
    (offer) => offer.repositoryId === repository.id && offer.sourceId === 'test.package',
  );
  let installation = (await api('/source-installations')).find((entry) => entry.sourceId === 'test.package');

  await page.goto(base + '/sources/installed');
  const secondUpdate = '**/api/source-installations/second.source/update';
  const secondName = (await api('/source-installations')).find((entry) => entry.sourceId === 'second.source').name;

  await page.route(secondUpdate, (route) => route.fulfill({ status: 409, json: { code: 'STALE_OFFER' } }));
  const [submittedUpdate] = await Promise.all([
    page.waitForResponse((response) => response.url().endsWith('/api/source-installations/test.package/update')),
    page.getByRole('button', { name: pt.sourceManager.updateAll, exact: true }).click(),
  ]);

  assert.equal(submittedUpdate.status(), 200);
  const waitingUpdate = (await submittedUpdate.json()).id;

  await page.getByRole('alert').filter({ hasText: secondName }).waitFor();
  await page.unroute(secondUpdate);
  await operation(waitingUpdate, 'WAITING_FOR_DOWNLOADS');
  await operationsPanel.locator(`[data-operation="${waitingUpdate}"]`).waitFor();
  // The operation tells its own progress, so the notice of the request goes away.
  const updateRequested = page.getByText(pt.sourceManager.updateRequested.split('{{')[0].trim(), { exact: false });

  await until(async () => (await updateRequested.count()) === 0, 'no request notice beside its operation');
  await page.getByRole('alert').filter({ hasText: secondName }).waitFor();
  await operationsPanel.getByRole('link', { name: pt.sourceManager.openDownloads }).waitFor();
  const eventsBeforeRestart = await page.evaluate(() => window.sourceManagementEventCount);
  const queriesBeforeRestart = metadataRequests.length;

  await stop(backend.child);
  await start();
  assert.equal((await api('/downloads/' + pausedJobs[0].id)).status, 'PAUSED');
  await operation(waitingUpdate, 'WAITING_FOR_DOWNLOADS');
  await until(
    () => page.evaluate((count) => window.sourceManagementEventCount > count, eventsBeforeRestart),
    'SSE reconnect invalidates source metadata',
  );
  await until(() => metadataRequests.length > queriesBeforeRestart, 'reconnect reloads metadata');
  await page
    .locator(`[data-operation="${waitingUpdate}"]`)
    .getByRole('button', { name: pt.sourceManager.cancelUpdate, exact: true })
    .click();
  await until(async () => (await api(`/source-operations/${waitingUpdate}`)).phase === 'CANCELLED', 'cancel waiting update');
  await operationsPanel.waitFor({ state: 'detached' });
  const cancelledUpdate = page.locator(`[data-operation-result="${waitingUpdate}"]`);

  await cancelledUpdate.getByText(pt.sourceManager.phase.CANCELLED, { exact: false }).waitFor();
  assert.equal(await updateRequested.count(), 0, 'the request notice does not come back with the result');
  await cancelledUpdate.getByRole('button', { name: pt.sourceManager.dismissOperationResult }).click();
  await cancelledUpdate.waitFor({ state: 'detached' });
  installation = (await api('/source-installations')).find((entry) => entry.sourceId === 'test.package');
  assert.equal(installation.version, '1.0.0');
  await api('/source-installations/test.package/update', 'POST', {
    expectedRevision: installation.revision,
    offerId: updateOffer.id,
    catalogRevision: updateOffer.catalogRevision,
    operationId: 'successful-update',
  });
  await operation('successful-update', 'WAITING_FOR_DOWNLOADS');
  await publish('1.0.1');
  await api('/source-repositories/' + repository.id + '/refresh', 'POST');
  await page.reload();
  await page.locator('[data-operation="successful-update"]').getByRole('button', { name: pt.sourceManager.resumeJob, exact: true }).click();
  await operation('successful-update');
  await operationsPanel.waitFor({ state: 'detached' });
  const successfulUpdate = page.locator('[data-operation-result="successful-update"]');

  await successfulUpdate.getByText(pt.sourceManager.phase.SUCCEEDED, { exact: false }).waitFor();
  await page.reload();
  const installedSource = page.locator('section[aria-labelledby="installations-heading"] [data-source-id="test.package"]');

  await installedSource.waitFor();
  assert.equal(await operationsPanel.count(), 0);
  assert.equal(await page.locator('[data-operation-result]').count(), 0);
  assert.ok(
    (await api('/source-catalog')).filter((offer) => offer.sourceId === 'test.package').every((offer) => !offer.newerThanInstalled),
  );
  assert.deepEqual((await api('/source-installations')).find((entry) => entry.sourceId === 'test.package').updates, []);
  assert.equal((await api('/downloads/' + pausedJobs[0].id)).status, 'COMPLETED');
  await publish('1.2.0', { corrupt: true });
  await api('/source-repositories/' + repository.id + '/refresh', 'POST');
  const broken = (await api('/source-catalog')).find((offer) => offer.repositoryId === repository.id && offer.sourceId === 'test.package');

  installation = (await api('/source-installations')).find((entry) => entry.sourceId === 'test.package');
  await api('/source-installations/test.package/update', 'POST', {
    expectedRevision: installation.revision,
    offerId: broken.id,
    catalogRevision: broken.catalogRevision,
    operationId: 'failed-update',
  });
  await until(async () => (await api('/source-operations/failed-update')).phase === 'FAILED', 'failed package validation');
  const failedUpdate = page.locator('[data-operation-result="failed-update"]');
  const failureAlert = failedUpdate.getByRole('alert');

  await failureAlert.waitFor();
  assert.ok((await failureAlert.innerText()).includes(pt.sourceManager.phase.FAILED));
  await operationsPanel.waitFor({ state: 'detached' });
  assert.equal((await api('/source-installations')).find((entry) => entry.sourceId === 'test.package').version, '1.1.0');
  // Forced reinstall: the origin restarted at an older version, which a plain update never installs.
  await publish('1.0.0');
  await api('/source-repositories/' + repository.id + '/refresh', 'POST');
  assert.deepEqual((await api('/source-installations')).find((entry) => entry.sourceId === 'test.package').updates, []);
  await page.reload();
  const reinstallCard = page.locator('section[aria-labelledby="installations-heading"] [data-source-id="test.package"]');

  await reinstallCard.getByRole('button', { name: pt.sourceManager.forceReinstall, exact: true }).click();
  const confirmReinstall = page.getByRole('button', { name: pt.sourceManager.confirmReinstall, exact: true });

  await confirmReinstall.waitFor();
  const reinstallMessage = await page
    .getByText(pt.sourceManager.forceReinstallChanged.split('{{name}}')[1].split('{{')[0].trim(), { exact: false })
    .first()
    .innerText();

  assert.ok(reinstallMessage.includes('1.1.0') && reinstallMessage.includes('1.0.0'), reinstallMessage);
  await confirmReinstall.click();
  await until(
    async () => (await api('/source-installations')).find((entry) => entry.sourceId === 'test.package').version === '1.0.0',
    'forced reinstall',
  );
  // "Update all" leaves a single notice for the source once its update ends: the result.
  await publish('1.1.0');
  await page.reload();
  await api('/source-repositories/' + repository.id + '/refresh', 'POST');
  await page.getByRole('button', { name: pt.sourceManager.updateAll, exact: true }).click();
  const updatedNotice = page.locator('[data-operation-result]').filter({ hasText: pt.sourceManager.phase.SUCCEEDED });

  await updatedNotice.waitFor();
  await operationsPanel.waitFor({ state: 'detached' });
  assert.equal(await updateRequested.count(), 0, 'no request notice beside the result');
  assert.equal(await page.locator('.notice').count(), 1);
  await page.screenshot({ path: path.join(artifacts, 'pt-br-desktop-updated-source.png') });
  await publish('1.0.0');
  await api('/source-repositories/' + repository.id + '/refresh', 'POST');
  installation = (await api('/source-installations')).find((entry) => entry.sourceId === 'test.package');
  await api('/source-installations/test.package/reinstall', 'POST', {
    expectedRevision: installation.revision,
    offerId: installation.reinstallOffer.id,
    catalogRevision: installation.reinstallOffer.catalogRevision,
    operationId: 'back-to-the-older-version',
  });
  await operation('back-to-the-older-version');
  // Back to 1.1.0 for the rest of the scenario, by the scheduled refresh an administrator turns on. A manual refresh
  // only offers the version.
  await publish('1.1.0');
  const installedVersion = async (id) => (await api('/source-installations')).find((entry) => entry.sourceId === id).version;
  const updatesBefore = (await api('/source-operations')).length;

  await page.goto(base + '/settings?page=catalog');
  const period = page.locator('#repository-refresh-interval');
  const updateSources = page.locator('#repository-refresh-update-sources');
  const savePage = page.locator('[data-save-bar]');

  await page.getByLabel(pt['repositoryRefresh.updateSources'], { exact: true }).waitFor();
  assert.equal(await period.inputValue(), 'off');
  assert.ok((await updateSources.isChecked()) && (await updateSources.isDisabled()), 'on by default, without a schedule to follow');
  await page.getByRole('button', { name: pt['repositoryRefresh.runNow'], exact: true }).click();
  await until(async () => (await api('/automation/repositories')).latest?.updatesAvailable > 0, 'manual refresh');
  assert.equal((await api('/automation/repositories')).latest.updatesStarted, 0);
  assert.equal(await installedVersion('test.package'), '1.0.0');
  await period.selectOption('24');
  assert.equal((await api('/automation/repositories')).intervalHours, null, 'nothing is saved before Salvar');
  await savePage.click();
  await until(async () => (await installedVersion('test.package')) === '1.1.0', 'automatic source update');
  assert.equal(await installedVersion('second.source'), '1.0.0');
  assert.equal((await api('/source-operations')).length, updatesBefore + 1);
  const schedule = await api('/automation/repositories');

  assert.equal(schedule.intervalHours, 24);
  assert.equal(schedule.updateSources, true);
  assert.equal(schedule.latest.origin, 'SCHEDULED');
  assert.equal(schedule.latest.updatesStarted, 1);
  assert.equal(schedule.updatesWaiting, false);

  for (const [locale, catalog] of [
    ['en-us', en],
    ['pt-br', pt],
  ]) {
    await api('/me/language', 'PUT', { language: locale });

    for (const [size, viewport] of [
      ['mobile', { width: 390, height: 844 }],
      ['desktop', { width: 1440, height: 1000 }],
    ]) {
      await page.setViewportSize(viewport);
      await page.reload();
      await page.getByLabel(catalog['repositoryRefresh.updateSources'], { exact: true }).waitFor();
      await page.getByText(catalog['repositoryRefresh.updatesStarted'].replace('{{count}}', '1'), { exact: false }).waitFor();
      assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= document.documentElement.clientWidth));
      await page.screenshot({ path: path.join(artifacts, `${locale}-${size}-source-updates.png`), fullPage: true });
    }
  }

  await updateSources.uncheck();
  await savePage.click();
  await until(async () => !(await api('/automation/repositories')).updateSources, 'only manual updates');
  assert.equal((await api('/automation/repositories')).intervalHours, 24);
  await publish('1.1.0', { unavailable: true });
  await api('/source-repositories/' + repository.id + '/refresh', 'POST');
  assert.ok((await api('/source-catalog')).length > 0);
  assert.ok((await api('/source-repositories')).find((entry) => entry.id === repository.id).errorCode);
  await publish('1.1.0');
  // A work that is not due is opened without querying its source, even after the source changed;
  // the work page refresh reads it again with the installed revision.
  assert.equal((await api('/library/resolve?source=test.package&id=' + id)).chaptersNeedRefresh, false);
  const refreshed = await api('/library/entries/' + id + '/details', 'POST', {
    expectedBindingRevision: saved.manga.bindingRevision,
    part: 'ALL',
  });
  let revalidatedOnOpen = false;
  const watchOpen = (response) => {
    if (new URL(response.url()).pathname === '/api/library/entries/' + id + '/details' && response.request().method() === 'POST') {
      revalidatedOnOpen = true;
    }
  };

  page.on('response', watchOpen);
  await page.goto(base + canonical);
  await page.getByRole('heading', { name: refreshed.manga.title, exact: true }).waitFor();
  page.off('response', watchOpen);
  assert.equal(revalidatedOnOpen, false);
  assert.equal((await api('/library/resolve?source=test.package&id=' + id)).chaptersNeedRefresh, false);
  const unfinished = await submitPaused({
    sourceId: 'test.package',
    mangaId: saved.manga.id,
    chapterIds: [refreshed.chapters[2].id],
    libraryId: id,
    expectedBindingRevision: saved.manga.bindingRevision,
  });

  for (const terminal of (await api('/source-operations')).filter((operation) =>
    ['SUCCEEDED', 'FAILED', 'CANCELLED'].includes(operation.phase),
  )) {
    assert.deepEqual(terminal.blockers, []);
    assert.deepEqual(terminal.writers, []);
    assert.equal(terminal.runtimeLeases, 0);
  }

  // Both languages and viewport sizes exercise real management and confirmation UI.
  for (const [locale, catalog] of [
    ['pt-br', pt],
    ['en-us', en],
  ]) {
    for (const [size, viewport] of [
      ['desktop', { width: 1440, height: 1000 }],
      ['mobile', { width: 390, height: 844 }],
    ]) {
      await api('/me/language', 'PUT', { language: locale });
      await page.setViewportSize(viewport);
      await page.goto(base + '/sources/repositories');
      await page.getByRole('heading', { name: catalog.sourceManager.repositories, exact: true }).waitFor();
      const editor = page.locator('.repository-form app-repository-headers-editor');

      assert.equal(await editor.locator('.repository-header-row').count(), 0);
      await editor.getByRole('button', { name: catalog.sourceManager.addHeader, exact: true }).click();
      const left = await editor.locator('.header-name').boundingBox();
      const right = await editor.locator('.header-value').boundingBox();

      if (size === 'desktop') {
        assert.ok(Math.abs(left.y - right.y) < 1 && Math.abs(left.height - right.height) < 1);
      } else {
        assert.ok(Math.abs(left.x - right.x) < 1 && Math.abs(left.width - right.width) < 1);
      }

      await editor
        .getByRole('button', {
          name: catalog.sourceManager.removeHeaderLabel.replace('{{number}}', '1'),
          exact: true,
        })
        .click();
      await until(async () => (await editor.locator('.repository-header-row').count()) === 0, 'empty header editor after removal');
      assert.equal(await page.locator('.source-card').count(), 0);
      await page.getByLabel(catalog.sourceManager.url, { exact: true }).fill(startup.indexUrl);
      const deniedResponse = page.waitForResponse((response) => response.url() === base + '/api/source-repositories/test');

      await page.getByRole('button', { name: catalog.sourceManager.testRepository, exact: true }).click();
      const denied = await deniedResponse;

      assert.equal(denied.status(), 422);
      const failure = await denied.json();

      assert.equal(failure.code, 'REPOSITORY_ACCESS_DENIED');
      const feedback = page.locator('.repository-form .repository-feedback');

      await feedback.getByRole('alert').waitFor();
      const failedBox = await feedback.boundingBox();
      const actionsBox = await page.locator('.repository-form-actions').boundingBox();

      assert.ok(failedBox.y >= actionsBox.y + actionsBox.height, 'error feedback follows form actions');
      assert.equal(failure.httpStatus, 403);
      assert.ok(failure.message.includes('permissions'));
      await page.getByRole('alert').waitFor();
      await page.getByRole('alert').getByText(catalog.lifecycleErrors.HTTP_FORBIDDEN, { exact: true }).waitFor();
      await editor.getByRole('button', { name: catalog.sourceManager.addHeader, exact: true }).click();
      await editor.locator('.header-name').fill(repositoryHeaders[0].name);
      await editor.locator('.header-value').fill(repositoryHeaders[0].value);
      await editor.getByRole('button', { name: catalog.sourceManager.addHeader, exact: true }).click();
      await editor.locator('.header-name').nth(1).fill(repositoryHeaders[1].name);
      await editor.locator('.header-value').nth(1).fill(repositoryHeaders[1].value);
      await page.getByRole('button', { name: catalog.sourceManager.testRepository, exact: true }).click();
      await page
        .getByRole('status')
        .getByText(catalog.sourceManager.testRepositorySuccess.replace('{{count}}', '2'), {
          exact: true,
        })
        .waitFor();
      const succeededBox = await page.locator('.repository-form .repository-feedback').boundingBox();
      const succeededActions = await page.locator('.repository-form-actions').boundingBox();

      assert.ok(succeededBox.y >= succeededActions.y + succeededActions.height, 'success feedback follows the same actions');
      await editor.getByRole('button', { name: catalog.sourceManager.showHeaderValue, exact: true }).first().click();
      await until(async () => (await editor.locator('.header-value').first().getAttribute('type')) === 'text', 'header value revealed');
      await editor.getByRole('button', { name: catalog.sourceManager.hideHeaderValue, exact: true }).first().press('Enter');
      await until(async () => (await editor.locator('.header-value').first().getAttribute('type')) === 'password', 'header value masked');
      await page.locator('.page-heading h1').click();
      await page.screenshot({
        path: path.join(artifacts, locale + '-' + size + '-repositories.png'),
        fullPage: true,
      });
      await page
        .getByRole('navigation', { name: catalog.sourceManager.tabsNavigation, exact: true })
        .getByRole('link', { name: catalog.sourceManager.tabSources, exact: true })
        .click();
      await page.waitForURL(base + '/sources/installed');
      const installedHeading = page.getByRole('heading', { name: catalog.sourceManager.installed, exact: true });

      await installedHeading.waitFor();
      await page.goBack();
      await page.waitForURL(base + '/sources/repositories');
      await page.getByRole('heading', { name: catalog.sourceManager.repositories, exact: true }).waitFor();
      await page.goForward();
      await page.waitForURL(base + '/sources/installed');
      await installedHeading.waitFor();
      await page.reload();
      await installedHeading.waitFor();
      await page.getByRole('button', { name: catalog.sourceManager.openCatalog, exact: true }).click();
      const localizedDialog = page.getByRole('dialog', {
        name: catalog.sourceManager.catalog,
        exact: true,
      });

      await localizedDialog.getByRole('searchbox', { name: catalog.sourceManager.filterName }).waitFor();
      // Both sources are installed here; show them to check the localized offer layout.
      await localizedDialog.getByRole('checkbox', { name: catalog.sourceManager.hideInstalled }).uncheck();
      await localizedDialog.getByText(catalog.sourceManager.manifestVersion, { exact: true }).first().waitFor();
      assert.ok(await localizedDialog.evaluate((dialog) => dialog.scrollWidth <= dialog.clientWidth));
      await localizedDialog.getByRole('button', { name: catalog.sourceManager.closeCatalog }).click();

      assert.equal(await page.locator('#repository-heading').count(), 0);
      assert.equal(
        await page
          .getByRole('navigation', { name: catalog.sourceManager.tabsNavigation, exact: true })
          .getByRole('link', { name: catalog.sourceManager.tabSources, exact: true })
          .getAttribute('aria-current'),
        'page',
      );
      const card = page.locator('.source-card[data-source-id="test.package"]');

      await card.waitFor();
      assert.equal(await page.locator('[data-source-id="test.package"]:visible').count(), 1, 'installed source is rendered once');
      const identity = await card.locator('.source-identity').innerText();

      assert.ok(identity.includes(`test.package (${repository.name})`));
      assert.ok(identity.includes(catalog.sourceManager.version.replace('{{version}}', '1.1.0')));
      assert.ok(!identity.includes(repository.url));
      await card.getByRole('link', { name: catalog['sources.text10'], exact: true }).waitFor();
      await card.getByRole('button', { name: catalog['sources.text11'], exact: true }).waitFor();
      const uninstall = card.getByRole('button', {
        name: catalog.sourceManager.uninstall,
        exact: true,
      });

      assert.equal(await uninstall.locator('svg[lucideTrash2][aria-hidden="true"]').count(), 1);
      await uninstall.click();
      await page.getByRole('alertdialog').getByText(catalog.sourceManager.uninstallConsequence).waitFor();
      await page.keyboard.press('Escape');
      // The Optimus host and its dialog panel both carry the alertdialog role; wait for the message instead.
      await page.getByText(catalog.sourceManager.uninstallConsequence).waitFor({ state: 'hidden' });
      assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth));
      await page.evaluate(() => window.scrollTo(0, 0));
      await page.screenshot({
        path: path.join(artifacts, `${locale}-${size}-sources.png`),
        fullPage: true,
      });
    }
  }

  await api('/source-repositories/' + repository.id, 'DELETE', undefined, 204);
  // The peer keeps its own headers after the other repository is removed; only this editing endpoint returns them.
  const peerHeaders = await fetch(`${base}/api/source-repositories/${peer.id}/authentication`, {
    headers: { Cookie: `${session.name}=${session.value}` },
  });

  assert.equal(peerHeaders.status, 200);
  assert.ok((await peerHeaders.json()).headers.length > 0);
  assert.equal((await api('/source-installations')).find((entry) => entry.sourceId === 'test.package').originMissing, true);
  await page.goto(base + '/sources/installed');
  const orphanedCard = page.locator('.source-card[data-source-id="test.package"]');

  await orphanedCard.getByText(en.sourceManager.originMissing, { exact: true }).waitFor();
  await orphanedCard.getByRole('button', { name: en.sourceManager.uninstall, exact: true }).click();
  await page.getByRole('alertdialog').getByRole('button', { name: en.sourceManager.confirmRemoval, exact: true }).click();
  await until(async () => !(await api('/source-installations')).some((entry) => entry.sourceId === 'test.package'), 'uninstall');
  assert.ok(!(await api('/sources')).some((source) => source.id === 'test.package'));
  await until(
    async () => (await page.locator('.source-card[data-source-id="test.package"]').count()) === 0,
    'uninstalled source card removed',
  );
  assert.equal((await api('/downloads/' + unfinished[0].id)).status, 'CANCELLED');
  assert.equal((await api('/downloads/' + unfinished[0].id)).errorCode, 'SOURCE_UNINSTALLED');
  const detached = await api('/library/entries/' + id);

  assert.equal(detached.manga.librarySourceId, 'unknown');
  assert.equal((await api('/downloads/' + completed.id)).status, 'COMPLETED');
  // The migration dialog runs the global search of the eligible sources for the work's title.
  const destinationRow = (sourceId) => page.locator(`.source-row[aria-labelledby="row-${sourceId}"]`);
  const destinationSearch = () =>
    page.waitForResponse((result) => result.request().method() === 'POST' && result.url().endsWith('/catalog/second.source/search'));
  const openMigration = async (catalog) => {
    const pending = destinationSearch();

    await page.getByRole('button', { name: catalog['library.workActions'], exact: true }).click();
    await page.getByRole('menuitem', { name: catalog.migration.title, exact: true }).click();
    let result = await pending;

    if (result.status() === 503 && (await result.json()).code === 'RUNTIME_UNAVAILABLE') {
      const retried = destinationSearch();

      await destinationRow('second.source').getByRole('button', { name: catalog.search.global.retry, exact: true }).click();
      result = await retried;
    }

    assert.equal(result.status(), 200, await result.text());
  };
  const chooseDestination = async (catalog) => {
    await destinationRow('second.source').getByRole('link').filter({ hasText: 'Packaged 1.0.0' }).first().click();
    await page.getByText(catalog.migration.confirmHelp, { exact: true }).waitFor();
    assert.ok(await page.getByRole('checkbox', { name: catalog.migration.keepDownloads, exact: true }).isChecked());
    assert.ok(await page.getByRole('checkbox', { name: catalog.migration.useSourceTitle, exact: true }).isChecked());
    await page.getByRole('heading', { name: catalog.migration.from, exact: true }).waitFor();
    await page.getByRole('heading', { name: catalog.migration.to, exact: true }).waitFor();

    // Both sides link to the work here and on its source's site, in another tab.
    const links = (side) =>
      page
        .getByRole('region', { name: catalog.migration[side], exact: true })
        .getByRole('link')
        .evaluateAll((anchors) =>
          anchors.map((anchor) => ({ text: anchor.textContent.trim(), href: anchor.getAttribute('href'), target: anchor.target })),
        );

    for (const [side, internal] of [
      ['from', '/manga/unknown/' + id],
      ['to', '/search/second.source/'],
    ]) {
      const [here, site] = await links(side);

      assert.ok(here.text.startsWith(catalog['checks.openWork']) && here.href.startsWith(internal), JSON.stringify(here));
      assert.ok(site.text.startsWith(catalog['search.text12']) && /^https?:/.test(site.href), JSON.stringify(site));
      assert.deepEqual([here.target, site.target], ['_blank', '_blank']);
    }

    // Each cover keeps its small frame instead of filling the dialog.
    for (const cover of await page.locator('.migration-cover').all()) {
      assert.ok((await cover.boundingBox()).width < 120);
    }
  };

  for (const [locale, catalog] of [
    ['pt-br', pt],
    ['en-us', en],
  ]) {
    for (const [size, viewport] of [
      ['desktop', { width: 1440, height: 1000 }],
      ['mobile', { width: 390, height: 844 }],
    ]) {
      await api('/me/language', 'PUT', { language: locale });
      await page.setViewportSize(viewport);
      await page.goto(base + canonical);
      await page.waitForURL(base + '/manga/unknown/' + id);
      await page.reload();
      await openMigration(catalog);
      await chooseDestination(catalog);
      assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth));
      await page.screenshot({
        path: path.join(artifacts, `${locale}-${size}-migration.png`),
        fullPage: true,
      });
      await page.getByRole('button', { name: catalog.migration.back, exact: true }).click();
      await destinationRow('second.source').waitFor();
      await page.getByRole('button', { name: catalog.migration.abandon, exact: true }).click();
      await page.getByRole('dialog').waitFor({ state: 'detached' });
      assert.equal((await api('/library/entries/' + id)).manga.librarySourceId, 'unknown');
    }
  }

  // Reinstall never restores bindings or jobs. Explicit migration retains the stable ID.
  const peerOffer = (await api('/source-catalog')).find((offer) => offer.repositoryId === peer.id && offer.sourceId === 'test.package');

  await api('/source-installations', 'POST', {
    offerId: peerOffer.id,
    catalogRevision: peerOffer.catalogRevision,
    operationId: 'reinstall',
  });
  await operation('reinstall');
  assert.equal((await api('/downloads/' + unfinished[0].id)).status, 'CANCELLED');
  assert.equal((await api('/library/entries/' + id)).manga.librarySourceId, 'unknown');
  // The operation ends when the installation is durable; the runner loads it right after.
  await until(
    async () => (await api('/source-installations')).find((entry) => entry.sourceId === 'test.package')?.status === 'READY',
    'reinstalled source ready',
  );
  await page.reload();
  await api('/catalog/second.source/search', 'POST', { query: 'Conflict title' });
  const conflictEntry = await api('/library/second.source/18446744073709551615', 'PUT');

  await page.route('**/catalog/test.package/search', (route) =>
    route.fulfill({
      status: 502,
      contentType: 'application/json',
      body: '{"code":"RUNTIME_UNAVAILABLE"}',
    }),
  );
  await openMigration(en);
  await destinationRow('test.package').getByRole('alert').waitFor();
  await chooseDestination(en);
  await page.getByRole('button', { name: en.migration.confirm, exact: true }).click();
  await page.getByRole('alert').filter({ hasText: en.lifecycleErrors.LIBRARY_BINDING_CONFLICT }).waitFor();
  assert.equal((await api('/library/entries/' + id)).manga.librarySourceId, 'unknown');
  await api('/library/entries/' + conflictEntry.manga.libraryId, 'DELETE', undefined, 204);
  await page.unroute('**/catalog/test.package/search');
  await page.getByRole('button', { name: en.migration.confirm, exact: true }).click();
  await page.waitForURL(/\/manga\/(?:test\.package|second\.source)\/mh-/);
  await page.reload();
  assert.equal((await api('/library/entries/' + id)).manga.libraryId, id);
  await page.goto(base + '/manga/test.package/18446744073709551615');
  await page.waitForURL(base + '/manga/second.source/' + id);
  await page.reload();
  const assertServerLibraryActions = async () => {
    await page.getByRole('button', { name: en['library.workActions'], exact: true }).click();
    await page.getByRole('menuitem', { name: en['library.remove'], exact: true }).waitFor();
    await page.keyboard.press('Escape');
  };

  await assertServerLibraryActions();
  await page.goto(base + '/downloads');
  await until(async () => (await page.locator('.job-title h3 a').count()) === 3, 'historical job links');

  for (const href of await page.locator('.job-title h3 a').evaluateAll((links) => links.map((link) => link.getAttribute('href')))) {
    assert.equal(href, '/manga/second.source/' + id);
  }

  await page.goto(base + '/manga/second.source/' + id);
  await assertServerLibraryActions();
  await stop(backend.child);
  await start();
  await page.reload();
  await assertServerLibraryActions();
  const retained = (await api('/source-installations')).map((source) => ({
    sourceId: source.sourceId,
    revision: source.revision,
  }));

  await page.goto(base + '/sources/installed');
  await api('/source-repositories/' + peer.id, 'DELETE', undefined, 204);
  await page.goto(base + '/sources/repositories');
  await page.getByText(en.sourceManager.noRepositories, { exact: true }).waitFor();
  const gatedSources = page
    .getByRole('navigation', { name: en.sourceManager.tabsNavigation, exact: true })
    .getByRole('link', { name: en.sourceManager.tabSources, exact: true });

  assert.equal(await gatedSources.getAttribute('href'), '/sources/installed');
  assert.deepEqual(
    (await api('/source-installations')).map((source) => ({
      sourceId: source.sourceId,
      revision: source.revision,
    })),
    retained,
  );
  await gatedSources.click();
  await page.waitForURL(base + '/sources/installed');
  await page.reload();
  await page.getByRole('heading', { name: en.sourceManager.installed, exact: true }).waitFor();
  await api('/source-repositories', 'POST', { url: peer.url, headers: repositoryHeaders });
  const runnerSettings = await api('/settings/runner');
  const runnerState = async () => (await api('/settings/runner/status')).process.state;

  await api('/settings/runner', 'PUT', { ...runnerSettings, idleMinutes: 1 });
  const offlineIndex = path.join(owned, 'offline-index.json');
  const offlineSourceId = 'offline.source';

  await publish('1.0.0', { sources: [{ id: offlineSourceId, version: '1.0.0' }] });
  const publicIndex = await fetch(new URL('/index.json', startup.indexUrl));

  assert.equal(publicIndex.status, 200);
  const offlineDocument = await publicIndex.json();

  offlineDocument.name = 'Offline distribution fixture';
  await writeFile(offlineIndex, JSON.stringify(offlineDocument));
  const offlineUrl = pathToFileURL(offlineIndex).href;

  for (const [locale, catalog] of [
    ['pt-br', pt],
    ['en-us', en],
  ]) {
    for (const viewport of [
      { width: 1440, height: 1000 },
      { width: 390, height: 844 },
    ]) {
      await api('/me/language', 'PUT', { language: locale });
      await page.setViewportSize(viewport);
      await page.goto(base + '/sources/repositories');
      await page.getByLabel(catalog.sourceManager.url, { exact: true }).fill(offlineUrl);
      await page.getByRole('button', { name: catalog.sourceManager.testRepository, exact: true }).click();
      await page
        .getByRole('status')
        .getByText(catalog.sourceManager.testRepositorySuccess.replace('{{count}}', '1'), {
          exact: true,
        })
        .waitFor();
    }
  }

  // Close the UI connection so its source discovery cannot prewarm the runner during the repository calls.
  await page.goto('about:blank');
  await until(async () => (await runnerState()) === 'STOPPED', 'idle stdio runner stops', 75_000);
  assert.equal((await api('/source-repositories/test', 'POST', { url: offlineUrl })).extensionCount, 1);
  const offline = await api('/source-repositories', 'POST', { url: offlineUrl }, 200);
  const offlineCatalog = await api('/source-repositories/' + offline.id + '/refresh', 'POST');

  const offlineOffer = (await api('/source-catalog')).find(
    (offer) => offer.repositoryId === offline.id && offer.sourceId === offlineSourceId,
  );

  assert.equal((await api('/source-repositories/' + offline.id + '/index')).name, offlineDocument.name);
  assert.equal(await runnerState(), 'STOPPED');
  assert.ok(!(await api('/source-installations')).some((source) => source.sourceId === offlineSourceId));
  await api('/source-installations', 'POST', {
    offerId: offlineOffer.id,
    catalogRevision: offlineCatalog.catalogRevision,
    operationId: 'offline-install',
  });
  await operation('offline-install');
  await api('/sources');
  await until(
    async () => (await api('/source-installations')).some((source) => source.sourceId === offlineSourceId && source.status === 'READY'),
    'explicit installation from the local index becomes usable',
  );
  assert.ok((await api('/sources')).some((source) => source.id === offlineSourceId));
  await page.goto(base + '/sources/repositories');
  await page.getByText(offlineDocument.name, { exact: true }).waitFor();
  assert.deepEqual(errors, []);
  assert.deepEqual(cspViolations, [], 'content security policy violations');
  const logs = diagnostics();

  assert.ok(!logs.includes(repositoryToken) && !logs.includes(authorizationValue));

  // Headers live encrypted in business SQLite: neither the database nor its journal holds the token.
  for (const file of ['business.sqlite', 'business.sqlite-wal']) {
    const target = path.join(owned, 'business', 'data', file);

    assert.ok(!existsSync(target) || !(await readFile(target)).includes(Buffer.from(repositoryToken)), file);
  }

  assert.equal(existsSync(path.join(owned, 'business/distribution-credentials/headers.json')), false);
  await writeFile(
    path.join(artifacts, 'report.json'),
    JSON.stringify(
      {
        application: 'Ktor + stdio runner + local distribution/images',
        locales: ['pt-br', 'en-us'],
        viewports: ['desktop', 'mobile'],
        install: true,
        testRepositoryReportsCountWithoutPersistence: true,
        formFeedbackConsistentlyBelowActions: true,
        headerValueMaskToggleWithKeyboard: true,
        consecutiveHeaderEditsPreserved: true,
        metadataIdleHasNoPolling: true,
        metadataStopsAfterTerminalOperations: true,
        sseReconnectReloadsMetadata: true,
        separateTabUrls: true,
        tabsReloadAndHistory: true,
        sourcesTabDisabledWithoutRepositories: true,
        emptyRepositoriesRedirectWithoutInstallations: true,
        sourcesTabStaysEnabledWithInstallations: true,
        addingRepositoryReenablesSourcesTab: true,
        emptySourcesRequireInstallation: true,
        headersInitiallyHaveNoRows: true,
        privateRepositoryRegistration: true,
        repositoryCardsHaveIndexNameAndExternalLink: true,
        savedHeadersLoadedForEditingWithoutCaching: true,
        repositoryUrlCanBeEdited: true,
        credentialReplacementRemoval: true,
        runnerOfflineRepositoryManagement: true,
        privatePackageDownload: true,
        secretsAbsentFromPublicStateAndDatabase: true,
        download: true,
        pausedUpdateRestart: true,
        cancelUpdate: true,
        successfulUpdate: true,
        failedUpdatePreservesPrior: true,
        repositoryOutagePreservesCatalog: true,
        originRemoval: true,
        uninstall: true,
        reinstallWithoutBinding: true,
        explicitMigration: true,
        independentSearchFailure: true,
        destinationConflict: true,
        historicalJobLinks: true,
        canonicalReload: true,
        pageErrors: errors,
      },
      null,
      2,
    ),
  );
  console.log('Source management UI and local HTTP download integration passed.');
} catch (error) {
  if (page) {
    await page.screenshot({ path: path.join(artifacts, 'failure.png'), fullPage: true });
    await writeFile(path.join(artifacts, 'failure.html'), await page.content());
  }

  await writeFile(path.join(artifacts, 'failure.txt'), `${error.stack ?? error}\n${diagnostics()}`);

  throw error;
} finally {
  await browser?.close();

  for (const child of children.reverse()) {
    await stop(child);
  }

  const target = path.resolve(owned);

  assert.ok(target.startsWith(path.resolve(tmpdir()) + path.sep) && path.basename(target).startsWith('manga-source-ui-'));
  await rm(target, { recursive: true, force: true, maxRetries: 10, retryDelay: 200 });
}
