/* global document -- evaluated only inside the test browser. */
// Reading API keys against the real application: two users of different roles create keys in
// Preferências through the creation dialog with the keyboard, copy the secret shown once, read the
// reading API with it, see only their own keys and revoke one through the shared confirmation dialog,
// in both languages; the OPDS instructions start collapsed.
import assert from 'node:assert/strict';
import { readFileSync, existsSync } from 'node:fs';
import { mkdir, mkdtemp, rm, writeFile } from 'node:fs/promises';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { chromium } from 'playwright';
import { watchContentSecurity } from './content-security.mjs';
import { launchBackend } from './runner-fixture.mjs';

const project = path.resolve(fileURLToPath(new URL('../../', import.meta.url)));
const owned = await mkdtemp(path.join(tmpdir(), 'manga-api-keys-'));
const pt = JSON.parse(readFileSync(path.join(project, 'frontend/src/i18n/pt-br.json'), 'utf8'));
const en = JSON.parse(readFileSync(path.join(project, 'frontend/src/i18n/en-us.json'), 'utf8'));
const children = [];
const delay = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const fill = (text, values) => text.replaceAll(/\{\{(\w+)\}\}/g, (_, name) => values[name]);
const freePort = async () => {
  const server = createServer();

  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const { port } = server.address();

  await new Promise((resolve) => server.close(resolve));

  return port;
};
let browser;
const headers = path.join(owned, 'business/distribution-credentials');

await mkdir(headers, { recursive: true });
await writeFile(path.join(headers, 'headers.json'), JSON.stringify({ version: 1, migrationComplete: true, entries: {} }));

try {
  const port = await freePort();
  const base = `http://127.0.0.1:${port}`;
  const backend = launchBackend(project, owned, port, [
    '--manga.scheduler-enabled=false',
    `--manga.sqlite.migration-locations=classpath:db/migration,filesystem:${path
      .join(project, 'backend/server/src/test/resources/db/personal-libraries-ui')
      .replaceAll('\\', '/')}`,
    `--manga.public-url=${base}`,
  ]);

  children.push(backend.child);
  await backend.waitUntilReady();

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
  const admin = await signIn('/setup', 'admin', 'admin-password');

  for (const [username, role] of [
    ['ana', 'reader'],
    ['bia', 'curator'],
  ]) {
    const created = await fetch(`${base}/api/users`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Origin: base, Cookie: admin },
      body: JSON.stringify({ username, password: `${username}-password`, role }),
    });

    assert.equal(created.status, 200);
  }

  const read = (key) => fetch(`${base}/api/reading/v1/manga`, { headers: { 'X-API-Key': key } }).then((response) => response.status);
  const chrome = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe';
  const executablePath = process.env.MANGA_BROWSER_EXECUTABLE || (process.platform === 'win32' && existsSync(chrome) ? chrome : undefined);

  browser = await chromium.launch({ headless: true, ...(executablePath ? { executablePath } : {}) });
  const cspViolations = watchContentSecurity(browser);
  const errors = [];
  const open = async (username, locale) => {
    const context = await browser.newContext({ viewport: { width: 1280, height: 900 }, locale });

    await context.grantPermissions(['clipboard-read', 'clipboard-write'], { origin: base });
    const page = await context.newPage();
    const english = locale.startsWith('en');

    page.on('pageerror', (error) => errors.push(`${username}: ${error.message}`));
    page.on('console', (message) => process.env.DEBUG_UI && console.log(username, message.type(), message.text()));
    page.on('response', (response) => process.env.DEBUG_UI && console.log(username, response.status(), response.url()));
    await page.goto(`${base}/my-library`);
    await page.getByRole('heading', { name: english ? 'Sign in' : 'Entrar', exact: true }).waitFor();
    await page.getByLabel(english ? 'Username' : 'Nome de usuário', { exact: true }).fill(username);
    await page.locator('#login-password').fill(`${username}-password`);
    await page.getByRole('button', { name: english ? 'Sign in' : 'Entrar', exact: true }).click();
    await page.waitForURL((url) => url.pathname === '/my-library');

    return { context, page };
  };

  /** Opens the creation dialog and creates a key from the keyboard alone; returns the secret shown once. */
  const createKey = async (page, catalog, name) => {
    const opener = page.getByRole('button', { name: catalog['apiKeys.createTitle'], exact: true });

    await opener.focus();
    await page.keyboard.press('Enter');
    const dialog = page.getByRole('dialog', { name: catalog['apiKeys.createTitle'] });
    const input = dialog.getByLabel(catalog['apiKeys.name'], { exact: true });

    // Focus starts in the name field, empty on every opening.
    await page.waitForFunction(() => document.activeElement?.id === 'api-key-name');
    assert.equal(await input.inputValue(), '');
    await page.keyboard.type(name);
    // Enter submits once the typed name enabled the create button.
    await dialog.getByRole('button', { name: catalog['apiKeys.create'], exact: true }).and(page.locator(':enabled')).waitFor();
    await page.keyboard.press('Enter');
    await dialog.getByText(fill(catalog['apiKeys.createdTitle'], { name }), { exact: true }).waitFor();
    await input.waitFor({ state: 'detached' });
    const secret = await dialog.getByLabel(catalog['apiKeys.secret'], { exact: true }).inputValue();

    assert.match(secret, /^mhk_[A-Za-z0-9_-]{43}$/);

    return secret;
  };

  // Ana (reader, Portuguese) opens the page from its address and creates a key with the keyboard.
  const ana = await open('ana', 'pt-BR');

  await ana.page.goto(`${base}/preferences?page=api-keys`);
  await ana.page.getByRole('heading', { name: pt['preferences.pages.api-keys'], exact: true }).first().waitFor();
  await ana.page.getByText(pt['apiKeys.empty'], { exact: true }).waitFor();
  await ana.page.getByText(base, { exact: true }).waitFor();
  // The OPDS instructions start collapsed and open from their header.
  const opdsAddress = ana.page.getByText(`${base}/api/opds/v1.2`, { exact: true });

  assert.equal(await opdsAddress.isVisible(), false, 'the OPDS panel starts collapsed');
  await ana.page.getByRole('button', { name: pt['apiKeys.opds.title'] }).click();
  await opdsAddress.waitFor();
  const phone = await createKey(ana.page, pt, 'Celular');

  // Copy puts exactly the secret in the clipboard; the key reads the reading API.
  await ana.page.getByRole('button', { name: pt['apiKeys.copy'], exact: true }).press('Enter');
  await ana.page.getByRole('button', { name: pt['apiKeys.copied'], exact: true }).waitFor();
  assert.equal(await ana.page.evaluate(() => navigator.clipboard.readText()), phone);
  assert.equal(await read(phone), 200);

  // Dismissed, the dialog closes, focus returns to its opener and the secret is gone for good.
  await ana.page.getByRole('button', { name: pt['apiKeys.dismiss'], exact: true }).click();
  await ana.page.getByLabel(pt['apiKeys.secret'], { exact: true }).waitFor({ state: 'detached' });
  await ana.page.waitForFunction(
    (label) => document.activeElement?.closest('p-button')?.textContent?.trim() === label,
    pt['apiKeys.createTitle'],
  );

  // The tab links to the Swagger UI of the contract; with the key typed in "Authorize", "Try it out" reads this server.
  const docsLink = ana.page.getByRole('link', { name: pt['apiKeys.docs'] });

  assert.equal(await docsLink.getAttribute('href'), `${base}/api/reading/v1/docs`);
  assert.equal(await docsLink.getAttribute('target'), '_blank');
  const [docs] = await Promise.all([ana.context.waitForEvent('page'), docsLink.click()]);

  docs.on('pageerror', (error) => errors.push(`docs: ${error.message}`));
  await docs.locator('.swagger-ui .info .title').getByText('Manga Happiness reading API').waitFor();
  await docs.locator('.swagger-ui .btn.authorize').first().click();
  await docs.locator('.swagger-ui .modal-ux input[type=text]').fill(phone);
  await docs.locator('.swagger-ui .modal-ux .auth-btn-wrapper button.authorize').click();
  await docs.locator('.swagger-ui .modal-ux .btn-done').click();
  await docs.locator('#operations-library-listManga .opblock-summary').click();
  await docs.locator('#operations-library-listManga .try-out__btn').click();
  await docs.locator('#operations-library-listManga .execute').click();
  await docs
    .locator('#operations-library-listManga .live-responses-table .response-col_status')
    .getByText('200', { exact: true })
    .waitFor();
  assert.ok((await docs.locator('#operations-library-listManga .request-url').innerText()).includes(`${base}/api/reading/v1/manga?`));
  await docs.close();

  // Neither the page nor the list shows the secret again.
  await ana.page.reload();
  const anaKeys = ana.page.getByRole('region', { name: pt['apiKeys.listTitle'] });

  await anaKeys.getByText('Celular', { exact: true }).waitFor();
  assert.ok(!(await ana.page.evaluate(() => document.body.innerText)).includes(phone), 'the secret is not shown again');
  const tablet = await createKey(ana.page, pt, 'Tablet');

  // Closing the dialog by Escape also forgets the secret.
  await ana.page.keyboard.press('Escape');
  await ana.page.getByLabel(pt['apiKeys.secret'], { exact: true }).waitFor({ state: 'detached' });
  assert.ok(!(await ana.page.evaluate(() => document.body.innerText)).includes(tablet), 'the secret is gone after Escape');

  // Revoking asks through the shared dialog: Escape keeps the key, confirming revokes it alone.
  const revoke = ana.page.getByRole('button', { name: fill(pt['apiKeys.revoke.named'], { name: 'Celular' }), exact: true });

  await revoke.focus();
  await ana.page.keyboard.press('Enter');
  await ana.page
    .getByRole('alertdialog')
    .getByText(fill(pt['apiKeys.revoke.message'], { name: 'Celular' }))
    .waitFor();
  await ana.page.keyboard.press('Escape');
  // The Optimus host and its panel both carry the alertdialog role; wait for the titled panel to go.
  await ana.page.getByRole('alertdialog', { name: pt['apiKeys.revoke.title'] }).waitFor({ state: 'detached' });
  assert.ok(await revoke.evaluate((element) => element === document.activeElement), 'focus returns to the revoke button');
  assert.equal(await read(phone), 200, 'a dismissed confirmation revokes nothing');
  await ana.page.keyboard.press('Enter');
  await ana.page
    .getByRole('alertdialog', { name: pt['apiKeys.revoke.title'] })
    .getByRole('button', { name: pt['apiKeys.revoke.confirm'], exact: true })
    .click();
  await ana.page.getByText(pt['apiKeys.revoked'], { exact: true }).waitFor();
  // The revoked key is deleted: it leaves the list, and Tablet stays.
  await anaKeys.getByText('Celular', { exact: true }).waitFor({ state: 'detached' });
  await anaKeys.getByText('Tablet', { exact: true }).waitFor();
  await revoke.waitFor({ state: 'detached' });
  assert.equal(await read(phone), 401);
  assert.equal(await read(tablet), 200);

  // Scopes, OPDS options and "Ocultar NSFW no OPDS" are one draft: nothing is written before "Salvar".
  const keyWrites = [];
  const captureKeyWrite = (request) => {
    const pathname = new URL(request.url()).pathname;

    if (request.method() !== 'GET' && pathname.startsWith('/api/me/')) {
      keyWrites.push(pathname);
    }
  };
  const tabletReading = ana.page.getByRole('checkbox', { name: fill(pt['apiKeys.scope.readingNamed'], { name: 'Tablet' }) });
  const tabletOpds = ana.page.getByRole('checkbox', { name: fill(pt['apiKeys.scope.opdsNamed'], { name: 'Tablet' }) });
  const hideOpds = ana.page.locator('label[for="hide-nsfw-opds"]');

  ana.page.on('request', captureKeyWrite);
  await tabletReading.uncheck();
  await tabletOpds.check();
  await hideOpds.click();
  assert.deepEqual(keyWrites, []);
  await ana.page.reload();
  await tabletReading.waitFor();
  assert.equal(await tabletReading.isChecked(), true, 'an unsaved scope change is discarded');
  assert.equal(await tabletOpds.isChecked(), false);
  assert.equal(await read(tablet), 200);
  await tabletReading.uncheck();
  await tabletOpds.check();
  await hideOpds.click();
  await ana.page.getByRole('button', { name: pt['common.save'], exact: true }).click();
  await ana.page.getByText(pt['preferences.saved'], { exact: true }).waitFor();
  assert.deepEqual(keyWrites, ['/api/me/preferences/pages/api-keys']);
  ana.page.off('request', captureKeyWrite);
  assert.equal(await read(tablet), 401, 'the reading scope left the key');
  await ana.page.reload();
  await tabletOpds.waitFor();
  assert.equal(await tabletOpds.isChecked(), true);
  await tabletReading.check();
  await hideOpds.click();
  await ana.page.getByRole('button', { name: pt['common.save'], exact: true }).click();
  await ana.page.getByText(pt['preferences.saved'], { exact: true }).waitFor();
  assert.equal(await read(tablet), 200);

  // Bia (curator, English) has her own empty list and her own key.
  const bia = await open('bia', 'en-US');

  // The page address opens the API keys page directly.
  await bia.page.goto(`${base}/preferences?page=api-keys`);
  await bia.page.waitForURL((url) => url.searchParams.get('page') === 'api-keys');
  await bia.page.getByText(en['apiKeys.empty'], { exact: true }).waitFor();
  assert.equal(await bia.page.getByText('Celular', { exact: true }).count(), 0);
  const laptop = await createKey(bia.page, en, 'Laptop');

  await bia.page.getByRole('button', { name: en['apiKeys.dismiss'], exact: true }).click();
  await bia.page.getByRole('region', { name: en['apiKeys.listTitle'] }).getByText('Laptop', { exact: true }).waitFor();
  assert.equal(await read(laptop), 200);
  await ana.page.reload();
  await anaKeys.getByText('Tablet', { exact: true }).waitFor();
  assert.equal(await ana.page.getByText('Laptop', { exact: true }).count(), 0, 'keys are per user');

  const api = async (context, route, method = 'GET', data) => {
    const result = await context.request.fetch(`${base}/api${route}`, { method, data, headers: { Origin: base } });

    assert.ok(result.ok(), `${method} ${route}: ${result.status()}`);

    return result;
  };

  await api(ana.context, '/me/library/entries', 'POST', { libraryIds: ['fixture-a', 'fixture-b', 'fixture-c'] });

  for (const { page, locale, path, endpoint } of [
    { page: ana.page, locale: pt, path: '/my-library', endpoint: '/api/me/library' },
    { page: bia.page, locale: en, path: '/server-library', endpoint: '/api/library' },
  ]) {
    const paged = `**${endpoint}?**`;

    await page.route(paged, (route) => {
      const url = new URL(route.request().url());

      url.searchParams.set('size', '1');

      return route.continue({ url: url.href });
    });
    await page.goto(`${base}${path}`);
    const pagination = page.locator('app-library-pagination').getByRole('navigation', { name: locale['library.pagination'] });
    const heading = (name) => page.getByRole('heading', { name, exact: true });
    const next = pagination.getByRole('button', { name: locale['library.bulk.next'] });
    const previous = pagination.getByRole('button', { name: locale['library.bulk.previous'] });

    await heading('Atlas').waitFor();
    assert.equal(await previous.isDisabled(), true);
    await next.click();
    await heading('Atlas II').waitFor();
    await previous.click();
    await heading('Atlas').waitFor();
    await next.click();
    await heading('Atlas II').waitFor();
    await page.getByRole('searchbox', { name: locale['library.searchTitles'] }).fill('Contraponto');
    await heading('Contraponto').waitFor();
    await pagination.waitFor({ state: 'hidden' });
    await page.unroute(paged);
  }

  const personalCategory = (await (await api(ana.context, '/me/categories', 'POST', { name: 'Lendo' })).json()).id;

  await api(ana.context, '/me/library/entries/fixture-c/categories', 'PUT', { categoryIds: [personalCategory] });
  await ana.page.goto(`${base}/my-library`);
  const atlas = ana.page
    .getByRole('link', { name: 'Atlas', exact: false })
    .filter({ has: ana.page.getByRole('heading', { name: 'Atlas', exact: true }) });
  const serverFilter = ana.page.getByRole('combobox', { name: pt['library.filterServerCategories'] });
  const personalFilter = ana.page.getByRole('combobox', { name: pt['library.filterPersonalCategories'] });

  await ana.page.getByRole('searchbox', { name: pt['library.searchTitles'] }).fill('Atlas');
  await serverFilter.press('Enter');
  await ana.page.getByRole('option', { name: 'Semanal' }).click();
  await ana.page.keyboard.press('Escape');
  await ana.page.getByRole('option', { name: 'Semanal' }).waitFor({ state: 'hidden' });
  await personalFilter.press('Enter');
  await ana.page.getByRole('option', { name: pt['categories.uncategorized'] }).click();
  await ana.page.keyboard.press('Escape');
  await ana.page.getByRole('option', { name: pt['categories.uncategorized'] }).waitFor({ state: 'hidden' });
  await atlas.waitFor();
  assert.equal(await ana.page.getByRole('heading', { name: 'Atlas II', exact: true }).count(), 0);
  assert.equal(await ana.page.getByRole('heading', { name: 'Contraponto', exact: true }).count(), 0);
  await atlas.click();
  await ana.page.waitForURL((url) => url.pathname === '/manga/unknown/fixture-a');

  assert.equal(await ana.page.getByRole('combobox', { name: pt['categories.navigation'], exact: true }).count(), 0);
  const serverCategories = ana.page.locator('app-work-categories').filter({ hasText: pt['categories.navigation'] });

  await serverCategories.getByText('Semanal', { exact: true }).waitFor();
  const assignment = ana.page.getByRole('combobox', { name: pt['categories.personalTitle'] });
  let rejected = false;

  await ana.page.route('**/api/me/library/entries/fixture-a/categories', (route) => {
    if (!rejected) {
      rejected = true;

      return route.fulfill({ status: 404, json: { code: 'CATEGORY_NOT_FOUND' } });
    }

    return route.continue();
  });
  await assignment.press('Enter');
  await ana.page.getByRole('option', { name: 'Lendo' }).click();
  assert.equal(rejected, false, 'edits stay in the draft while the panel is open');
  await ana.page.keyboard.press('Escape');
  const retry = ana.page.getByRole('button', { name: pt['categories.retry'], exact: true });

  await retry.waitFor();
  const saved = ana.page.waitForResponse((response) => response.url().endsWith('/fixture-a/categories') && response.ok());

  await retry.click();
  assert.deepEqual(await (await saved).json(), { categoryIds: [personalCategory] });
  await ana.page.locator('p-multiselect').filter({ has: assignment }).click();
  await ana.page.getByRole('button', { name: pt['categories.clearSelection'], exact: true }).click();
  const cleared = ana.page.waitForResponse((response) => response.url().endsWith('/fixture-a/categories') && response.ok());

  await ana.page.getByRole('heading', { name: 'Atlas', exact: true }).click();
  assert.deepEqual(await (await cleared).json(), { categoryIds: [] });

  const workAction = async (page, locale, key) => {
    await page.getByRole('button', { name: locale['library.workActions'], exact: true }).click();

    return page.getByRole('menuitem', { name: locale[key], exact: true });
  };

  await ana.page.getByRole('button', { name: pt['library.removePersonal'], exact: true }).click();
  await ana.page.getByRole('button', { name: pt['library.addPersonal'], exact: true }).click();
  await ana.page.getByRole('button', { name: pt['library.removePersonal'], exact: true }).waitFor();
  await bia.page.setViewportSize({ width: 390, height: 844 });
  await bia.page.goto(`${base}/my-library`);
  const empty = bia.page.locator('.empty-state');
  const openBulk = empty.getByRole('button', { name: en['library.bulk.title'], exact: true });

  await openBulk.waitFor();
  assert.equal(await empty.getByRole('link', { name: en['library.openSearch'], exact: true }).count(), 0);
  await bia.page.getByRole('button', { name: en['shell.more'] }).click();
  await bia.page.getByRole('dialog').getByRole('link', { name: en['library.title'], exact: true }).waitFor();
  await bia.page.keyboard.press('Escape');
  const bulk = bia.page.getByRole('dialog', { name: en['library.bulk.title'] });
  const bulkQuery = bulk.getByRole('searchbox', { name: en['library.searchTitles'] });
  const resultArea = bulk.locator('.library-bulk-results');
  const eligiblePath = '**/api/me/library/eligible?**';
  const fixtureSearch = 'Scroll fixture';
  const filter = bulk.getByRole('combobox', { name: en['library.filterServerCategories'], exact: true });
  const addSelected = (qty) => bulk.getByRole('button', { name: fill(en['library.bulk.add'], { qty }), exact: true });
  const selectPage = bulk.getByRole('checkbox', { name: en['library.bulk.selectPage'], exact: true });

  await bia.page.route(eligiblePath, (route) => route.fulfill({ json: { items: [], hasMore: false, serverEmpty: true } }));
  await openBulk.click();
  const searchSources = bulk.getByRole('link', { name: en['search.text02'], exact: true });

  await bulk.getByText(en['library.bulk.serverEmpty'], { exact: true }).waitFor();
  assert.equal(await addSelected(0).isDisabled(), true);
  assert.equal(await selectPage.isDisabled(), true);
  await bulkQuery.fill('Missing');
  await bulk.getByText(en['library.bulk.empty'], { exact: true }).waitFor();
  assert.equal(await searchSources.count(), 0);
  await bulkQuery.fill('');
  await searchSources.click();
  await bia.page.waitForURL((url) => url.pathname.startsWith('/sources/'));
  await bia.page.unroute(eligiblePath);
  await bia.page.goto(`${base}/my-library`);
  await openBulk.click();
  await bulk.getByRole('table', { name: en['library.bulk.results'] }).waitFor();
  await bulk.getByRole('checkbox', { name: 'Atlas', exact: true }).waitFor();
  await bulkQuery.click({ trial: true });
  assert.equal(await bulkQuery.getAttribute('placeholder'), en['library.searchTitles']);
  assert.equal(await bulk.locator('app-library-search-field svg.lucide-search').count(), 1);
  const positions = () => Promise.all([bulk.boundingBox(), bulkQuery.boundingBox(), filter.boundingBox(), addSelected(0).boundingBox()]);
  const initial = await positions();

  const searchResponse = Promise.withResolvers();
  const coverPath = '**/api/library/entries/scroll-1/cover';

  await bia.page.route(coverPath, (route) =>
    route.fulfill({ path: path.join(project, 'packages/extractor-runner/test/fixtures/tall.png'), contentType: 'image/png' }),
  );
  await bia.page.route(eligiblePath, async (route) => {
    const query = new URL(route.request().url()).searchParams;

    if (query.get('q') !== fixtureSearch) {
      return route.continue();
    }

    const page = Number(query.get('page'));

    await searchResponse.promise;

    return route.fulfill({
      json: {
        items: Array.from({ length: 24 }, (_, index) => {
          const workNumber = (page - 1) * 24 + index + 1;

          return {
            libraryId: `scroll-${workNumber}`,
            sourceId: 'unknown',
            title: `${fixtureSearch} ${workNumber}`,
            coverUrl: workNumber === 1 ? '/api/library/entries/scroll-1/cover' : null,
          };
        }),
        hasMore: page === 1,
        serverEmpty: false,
      },
    });
  });

  try {
    await bulkQuery.fill(fixtureSearch);
    await bulk.locator('tbody tr.library-bulk-skeleton p-skeleton').first().waitFor();
    assert.equal(await selectPage.isDisabled(), true);
    assert.equal(await bulk.getByRole('checkbox', { name: 'Atlas', exact: true }).count(), 0);
  } finally {
    searchResponse.resolve();
  }

  const cover = bulk.getByRole('img', { name: fill(en['common.cover'], { title: `${fixtureSearch} 1` }) });

  await cover.waitFor();
  await cover.evaluate((image) => image.decode());
  await bulk.getByRole('checkbox', { name: `${fixtureSearch} 24`, exact: true }).waitFor();
  assert.ok(
    await resultArea.evaluate((element) => {
      element.scrollTop = element.scrollHeight;

      return element.scrollTop > 0 && element.parentElement.scrollTop === 0;
    }),
  );
  assert.deepEqual(await positions(), initial);

  const pagination = bulk.getByRole('navigation', { name: en['library.bulk.pagination'] });
  const previousPage = pagination.getByRole('button', { name: en['library.bulk.previous'] });
  const nextPage = pagination.getByRole('button', { name: en['library.bulk.next'] });
  const pageLabel = (page) => pagination.getByText(fill(en['library.bulk.page'], { page }), { exact: true });
  const firstPageWork = bulk.getByRole('checkbox', { name: `${fixtureSearch} 24`, exact: true });
  const secondPageWork = bulk.getByRole('checkbox', { name: `${fixtureSearch} 25`, exact: true });

  await pageLabel(1).waitFor();
  assert.equal(await previousPage.isDisabled(), true);
  await firstPageWork.check();
  const secondPageResponse = bia.page.waitForResponse((response) => {
    const url = new URL(response.url());

    return url.pathname === '/api/me/library/eligible' && url.searchParams.get('page') === '2' && response.ok();
  });

  await nextPage.click();
  assert.equal(new URL((await secondPageResponse).url()).searchParams.get('q'), fixtureSearch);
  await secondPageWork.waitFor();
  await pageLabel(2).waitFor();
  assert.equal(await nextPage.isDisabled(), true);
  assert.equal(await resultArea.evaluate((element) => element.scrollTop), 0);
  assert.equal(await firstPageWork.count(), 0);
  await secondPageWork.check();
  await addSelected(2).waitFor();
  await previousPage.click();
  await firstPageWork.waitFor();
  assert.equal(await firstPageWork.isChecked(), true);
  await firstPageWork.uncheck();
  await nextPage.click();
  await secondPageWork.waitFor();
  assert.equal(await secondPageWork.isChecked(), true);
  await secondPageWork.uncheck();

  await bia.page.unroute(eligiblePath);
  await bia.page.unroute(coverPath);
  const atlasResponse = bia.page.waitForResponse((response) => {
    const url = new URL(response.url());

    return url.pathname === '/api/me/library/eligible' && url.searchParams.get('q') === 'Atlas' && response.ok();
  });

  await bulkQuery.fill('Atlas');
  assert.equal(new URL((await atlasResponse).url()).searchParams.get('page'), '1');
  const atlasCheckbox = bulk.getByRole('checkbox', { name: 'Atlas', exact: true });
  const sequelCheckbox = bulk.getByRole('checkbox', { name: 'Atlas II', exact: true });
  const atlasRow = bulk.getByRole('row').filter({ has: bia.page.getByRole('checkbox', { name: 'Atlas', exact: true }) });

  await sequelCheckbox.waitFor();
  await selectPage.check();
  await addSelected(2).waitFor();
  assert.equal(await atlasCheckbox.isChecked(), true);
  assert.equal(await sequelCheckbox.isChecked(), true);
  await selectPage.uncheck();
  assert.equal(await addSelected(0).isDisabled(), true);
  assert.equal(await atlasCheckbox.isChecked(), false);
  assert.equal(await sequelCheckbox.isChecked(), false);

  await atlasRow.locator('label').click();
  assert.equal(await atlasCheckbox.isChecked(), true);
  await atlasRow.click({ position: { x: 8, y: 8 } });
  assert.equal(await atlasCheckbox.isChecked(), false);
  await atlasCheckbox.press('Space');
  assert.equal(await atlasCheckbox.isChecked(), true);

  const popup = bia.context.waitForEvent('page');

  await atlasRow.getByRole('link', { name: fill(en['library.bulk.details'], { title: 'Atlas' }), exact: true }).click();
  const details = await popup;

  await details.waitForURL((url) => url.pathname === '/manga/unknown/fixture-a');
  await details.getByRole('heading', { name: 'Atlas', exact: true }).waitFor();
  await details.close();
  assert.equal(await bulk.isVisible(), true);
  assert.equal(await atlasCheckbox.isChecked(), true);
  await bulk.getByRole('combobox', { name: en['library.filterServerCategories'] }).press('Enter');
  await bia.page.getByRole('option', { name: en['categories.uncategorized'], exact: true }).click();
  await bia.page.keyboard.press('Escape');
  const sequelResponse = bia.page.waitForResponse((response) => {
    const url = new URL(response.url());

    return url.pathname === '/api/me/library/eligible' && url.searchParams.get('q') === 'Atlas II' && response.ok();
  });

  await bulkQuery.fill('Atlas II');
  await sequelResponse;
  await sequelCheckbox.waitFor();
  await selectPage.press('Space');
  await addSelected(2).waitFor();
  await selectPage.press('Space');
  await addSelected(1).waitFor();
  assert.equal(await sequelCheckbox.isChecked(), false);
  await selectPage.check();
  await addSelected(2).click();
  await bulk.waitFor({ state: 'hidden' });
  await bia.page.reload();
  await bia.page.getByRole('heading', { name: 'Atlas II', exact: true }).waitFor();
  await bia.page.getByRole('heading', { name: 'Atlas', exact: true }).waitFor();

  await ana.page.route(eligiblePath, (route) => route.fulfill({ json: { items: [], hasMore: false, serverEmpty: true } }));
  await ana.page.goto(`${base}/my-library`);
  await ana.page.getByRole('button', { name: pt['library.bulk.title'], exact: true }).click();
  const readerBulk = ana.page.getByRole('dialog', { name: pt['library.bulk.title'] });

  await readerBulk.getByText(pt['library.bulk.noAvailable'], { exact: true }).waitFor();
  await readerBulk.getByRole('button', { name: fill(pt['library.bulk.add'], { qty: 0 }), exact: true }).waitFor();
  assert.equal(await readerBulk.getByRole('link', { name: pt['search.text02'], exact: true }).count(), 0);
  await ana.page.keyboard.press('Escape');
  await ana.page.unroute(eligiblePath);
  await bia.page.goto(`${base}/preferences?page=library`);
  await bia.page.waitForURL((url) => url.searchParams.get('page') === 'library');
  const autoAdd = bia.page.getByRole('checkbox', { name: en['preferences.personalLibrary.autoAdd'] });

  assert.equal(await autoAdd.isChecked(), false);
  const preference = bia.page.waitForResponse(
    (response) => response.request().method() === 'PUT' && response.url().endsWith('/api/me/preferences/pages/library'),
  );

  await autoAdd.check();
  await bia.page.getByRole('button', { name: en['common.save'], exact: true }).click();
  assert.ok((await preference).ok());
  await bia.page.reload();
  await autoAdd.waitFor();
  assert.ok(await autoAdd.isChecked());

  await ana.page.goto(`${base}/server-library`);
  await ana.page.waitForURL((url) => url.pathname === '/my-library');
  await ana.page.goto(`${base}/server-categories`);
  await ana.page.waitForURL((url) => url.pathname === '/my-library');
  await bia.page.goto(`${base}/manga/unknown/fixture-a`);
  await (await workAction(bia.page, en, 'library.remove')).click();
  const confirmation = bia.page.getByRole('alertdialog', { name: en['library.remove'] });

  await confirmation.getByText(fill(en['library.removeManyAccounts'], { count: 2 })).waitFor();
  await confirmation.getByRole('button', { name: en['library.bulk.cancel'], exact: true }).click();
  await confirmation.waitFor({ state: 'hidden' });
  assert.equal((await (await api(ana.context, '/me/library/entries/fixture-a')).json()).included, true);
  await (await workAction(bia.page, en, 'library.remove')).click();
  await confirmation.getByRole('button', { name: en['library.remove'], exact: true }).click();
  await bia.page.waitForURL((url) => url.pathname === '/server-library');
  assert.equal((await (await api(ana.context, '/me/library/entries/fixture-a')).json()).included, false);

  await bia.page.goto(`${base}/preferences?page=webhooks`);
  assert.equal(await bia.page.locator('[data-save-bar]').count(), 0, 'the webhook list saves nothing');
  await bia.page.getByRole('button', { name: en['webhooks.new'], exact: true }).click();
  await bia.page.waitForURL((url) => url.searchParams.get('webhook') === 'new');
  const completionEvent = 'download.completed_in_my_library';
  const completionLabel = en['webhooks.event.' + completionEvent];

  await bia.page.getByRole('checkbox', { name: completionLabel }).check();
  await bia.page.getByText(en['webhooks.personalDownloadHelp'], { exact: true }).waitFor();
  await bia.page.getByLabel(en['webhooks.name'], { exact: true }).fill('Personal completion');
  await bia.page.getByLabel(en['webhooks.url'], { exact: true }).fill(`${base}/example`);
  await bia.page.locator('#webhook-method').selectOption('POST');
  await bia.page.getByLabel(en['webhooks.sendBody'], { exact: true }).check();
  await bia.page.locator('#webhook-body').fill('{{work.title}} {{download.status}}');
  await bia.page.getByLabel(en['webhooks.sampleEvent'], { exact: true }).selectOption({ label: completionLabel });
  await bia.page.getByText('{{download.status}}', { exact: true }).waitFor();
  await bia.page.getByRole('button', { name: en['webhooks.preview'], exact: true }).click();
  await bia.page.getByRole('heading', { name: en['webhooks.previewTitle'], exact: true }).waitFor();
  await bia.page
    .getByText(/COMPLETED/, { exact: false })
    .last()
    .waitFor();
  // The subpage saves this webhook alone and keeps its address once created.
  await bia.page.getByRole('button', { name: en['common.save'], exact: true }).click();
  await bia.page.waitForURL((url) => !!url.searchParams.get('webhook') && url.searchParams.get('webhook') !== 'new');
  await bia.page.getByRole('heading', { name: en['webhooks.history'], exact: true }).waitFor();
  await bia.page.reload();
  await bia.page.getByLabel(en['webhooks.name'], { exact: true }).waitFor();
  assert.equal(await bia.page.getByLabel(en['webhooks.name'], { exact: true }).inputValue(), 'Personal completion');
  await bia.page.getByRole('link', { name: en['webhooks.backToList'] }).click();
  await bia.page.getByText('Personal completion', { exact: true }).waitFor();

  // No secret ever reaches the server logs.
  for (const secret of [phone, tablet, laptop]) {
    assert.ok(!backend.logs.includes(secret), 'no key in the logs');
  }

  assert.deepEqual(errors, []);
  assert.deepEqual(cspViolations, [], 'content security policy violations');
  console.log('Reading API keys UI: passed');
} finally {
  await browser?.close();

  for (const child of children) {
    child.kill();
  }

  await delay(300);
  await rm(owned, { recursive: true, force: true }).catch(() => undefined);
}
