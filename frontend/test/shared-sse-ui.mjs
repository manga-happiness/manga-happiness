import assert from 'node:assert/strict';
import { existsSync } from 'node:fs';
import { readFile } from 'node:fs/promises';
import { createServer } from 'node:http';
import path from 'node:path';
import { setTimeout } from 'node:timers/promises';
import { fileURLToPath } from 'node:url';
import { chromium } from 'playwright';

const browserAssets = fileURLToPath(new URL('../dist/browser/', import.meta.url));
const contentTypes = { '.css': 'text/css', '.html': 'text/html', '.js': 'text/javascript', '.json': 'application/json' };
const curator = { id: 'fixture-user', username: 'Curator', role: 'curator' };
const libraryItem = {
  libraryId: 'fixture-work',
  sourceId: 'fixture.source',
  id: 'work',
  title: 'Added while the stream was down',
  description: null,
  genres: [],
  coverUrl: null,
  url: null,
  categories: [],
};
const installation = {
  sourceId: 'fixture.source',
  name: 'Installed while the stream was down',
  language: 'en-us',
  version: '1.0.0',
  revision: 'one',
  hash: 'fixture-hash',
  status: 'PENDING',
  originKind: 'REPOSITORY',
  originMissing: false,
  updates: [],
  reinstallOffer: null,
};
const existingInstallation = { ...installation, sourceId: 'fixture.existing', name: 'Already installed' };
const streams = new Map();
const waiting = new Map();
let session = 1;
let enabled = true;
let allowConnection = true;
let opened = 0;
let peak = 0;
let library = [];
let installations = [existingInstallation];
let snapshot = { cursor: 0, jobs: [], sessions: [], interventions: [] };
const queued = (id) => ({ id, sourceId: installation.sourceId, status: 'QUEUED' });

function json(response, payload, status = 200) {
  response.writeHead(status, { 'Content-Type': 'application/json' });
  response.end(JSON.stringify(payload));
}

function event(name, data) {
  for (const response of streams.keys()) {
    response.write(`event: ${name}\ndata: ${JSON.stringify(data)}\n\n`);
  }
}

function connect(tab, response) {
  waiting.delete(response);
  streams.set(response, tab);
  opened++;
  peak = Math.max(peak, streams.size);
  response.writeHead(200, { 'Content-Type': 'text/event-stream', 'Cache-Control': 'no-cache' });
  response.write(': connection open\n\n');
}

async function handle(request, response) {
  const url = new URL(request.url, 'http://localhost');
  const endpoint = url.pathname;

  if (endpoint === '/api/setup') {
    return json(response, { required: false });
  }

  if (endpoint === '/api/auth/login' && request.method === 'POST') {
    request.resume();
    enabled = true;
    response.setHeader('Set-Cookie', `manga_session=${++session}; Path=/; HttpOnly; SameSite=Strict`);

    return json(response, curator);
  }

  if (endpoint.startsWith('/api/')) {
    if (!enabled || request.headers.cookie !== `manga_session=${session}`) {
      return json(response, { code: 'UNAUTHENTICATED' }, 401);
    }

    if (endpoint === '/api/events') {
      const tab = request.headers['x-fixture-tab'];

      assert.equal(typeof tab, 'string');
      response.once('close', () => {
        streams.delete(response);
        waiting.delete(response);
      });

      if (allowConnection) {
        connect(tab, response);
      } else {
        waiting.set(response, tab);
      }

      return;
    }

    const routes = {
      '/api/me': curator,
      '/api/me/language': { language: 'en-us' },
      '/api/runtime/compatibility': { state: 'COMPATIBLE' },
      '/api/runtime': snapshot,
      '/api/downloads': snapshot,
      '/api/library': url.search ? { items: library, hasMore: false, libraryEmpty: library.length === 0 } : library,
      '/api/library/filters': {},
      '/api/library/update-errors/count': { total: 0 },
      '/api/me/reading-progress/library': {},
      '/api/categories': [],
      '/api/sources': [],
      '/api/source-installations': installations,
      '/api/source-operations': [],
    };

    return Object.hasOwn(routes, endpoint) ? json(response, routes[endpoint]) : json(response, { endpoint }, 404);
  }

  const asset = path.extname(endpoint) ? path.resolve(browserAssets, `.${endpoint}`) : path.join(browserAssets, 'index.html');

  if (!asset.startsWith(browserAssets) || !existsSync(asset)) {
    response.writeHead(404).end();

    return;
  }

  response.writeHead(200, { 'Content-Type': contentTypes[path.extname(asset)] ?? 'application/octet-stream' });
  response.end(await readFile(asset));
}

async function until(predicate, description) {
  const deadline = Date.now() + 15000;

  while (!predicate()) {
    assert.ok(Date.now() < deadline, description);
    await setTimeout(25);
  }
}

const server = createServer((request, response) => {
  void handle(request, response).catch((error) => {
    console.error(error);
    response.destroy(error);
  });
});

await new Promise((resolve) => server.listen(0, resolve));
const base = `http://localhost:${server.address().port}`;
const systemChrome = 'C:/Program Files/Google/Chrome/Application/chrome.exe';
const executablePath =
  process.env.MANGA_BROWSER_EXECUTABLE || (process.platform === 'win32' && existsSync(systemChrome) ? systemChrome : undefined);
let browser;

try {
  browser = await chromium.launch({ headless: true, executablePath });
  const context = await browser.newContext({ locale: 'en-US', viewport: { width: 1280, height: 900 } });

  await context.addCookies([{ name: 'manga_session', value: String(session), url: base, httpOnly: true }]);
  const pages = new Map();

  await Promise.all(
    Array.from({ length: 8 }, async (_, index) => {
      const tab = String(index);
      const page = await context.newPage();

      pages.set(tab, page);
      await page.setExtraHTTPHeaders({ 'X-Fixture-Tab': tab });
      await page.goto(`${base}/server-library`);
      await page
        .locator('.desktop-connection')
        .filter({ hasText: /^Connected$/ })
        .waitFor();
    }),
  );
  assert.equal(opened, 1);
  assert.equal(peak, 1);
  const [leader] = streams.values();

  for (const [tab, page] of pages) {
    if (tab !== leader) {
      assert.equal(await page.evaluate(async () => (await fetch('/api/me')).status), 200);
    }
  }

  const sourceTabs = [...pages].filter(([tab]) => tab !== leader).slice(0, 2);

  for (const [, page] of sourceTabs) {
    await page.locator('aside a[href="/sources"]').click();
    await page.waitForURL('**/sources/search');
    await page.locator('.source-tabs a[href="/sources/installed"]').click();
    await page.waitForURL('**/sources/installed');
    await page.getByText(existingInstallation.name, { exact: true }).waitFor();
  }

  allowConnection = false;
  await pages.get(leader).close();
  pages.delete(leader);
  await until(() => streams.size === 0 && waiting.size === 1, 'The leader closed and the next tab is waiting to connect');
  library = [libraryItem];
  installations = [existingInstallation, installation];
  snapshot = { ...snapshot, cursor: 1, jobs: [queued('first-job')] };
  allowConnection = true;

  for (const [response, tab] of waiting) {
    connect(tab, response);
  }

  for (const [tab, page] of pages) {
    const title = sourceTabs.some(([sourceTab]) => sourceTab === tab) ? installation.name : libraryItem.title;

    await page.getByText(title, { exact: true }).waitFor();
    await page.locator('aside a[href="/downloads"] .nav-count').filter({ hasText: /^1$/ }).waitFor();
  }

  assert.equal(opened, 2);
  assert.equal(peak, 1);

  const [newLeader] = streams.values();
  const follower = sourceTabs.find(([tab]) => tab !== newLeader)[1];

  const updatedInstallation = { ...installation, name: 'Updated from the other tab', revision: 'two' };

  installations = [existingInstallation, updatedInstallation];
  snapshot = { ...snapshot, cursor: 2, jobs: [...snapshot.jobs, queued('second-job')] };
  event('source-management', { revision: 2 });
  event('snapshot', snapshot);
  await follower.getByText(updatedInstallation.name, { exact: true }).waitFor();
  await follower.locator('aside a[href="/downloads"] .nav-count').filter({ hasText: /^2$/ }).waitFor();

  enabled = false;
  event('session', { state: 'ended' });

  for (const response of streams.keys()) {
    response.end();
  }

  for (const page of pages.values()) {
    await page.waitForURL('**/login');
  }

  await until(() => streams.size === 0, 'Revocation closes the shared connection');
  await follower.locator('#login-username').fill(curator.username);
  await follower.getByLabel('Password', { exact: true }).fill('fixture-password');
  await follower.getByRole('button', { name: 'Sign in', exact: true }).click();

  for (const page of pages.values()) {
    await page
      .locator('.desktop-connection')
      .filter({ hasText: /^Connected$/ })
      .waitFor();
  }

  assert.equal(opened, 3);
  assert.equal(peak, 1);
  console.log('Shared SSE verified with eight HTTP/1.1 tabs, failover, reconciliation and shared reauthentication.');
} finally {
  await browser?.close();
  server.closeAllConnections();
  await new Promise((resolve) => server.close(resolve));
}
