/* global document, window, HTMLImageElement -- evaluated only inside the test browser. */
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { existsSync } from 'node:fs';
import { mkdir, mkdtemp, readFile, realpath, rm, writeFile } from 'node:fs/promises';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { launchBackend, storeControlledSource } from './runner-fixture.mjs';
import { crc32, gunzipSync, gzipSync } from 'node:zlib';
import { fileURLToPath } from 'node:url';
import { chromium } from 'playwright';
import { watchContentSecurity } from './content-security.mjs';

const root = fileURLToPath(new URL('../../', import.meta.url));
const project = path.resolve(root);
const owned = await mkdtemp(path.join(tmpdir(), 'manga-ui-'));
const artifacts = path.join(project, '.build/ui-smoke');
const children = [];
let browser;

await mkdir(artifacts, { recursive: true });
const fixtureHeaders = path.join(owned, 'business/distribution-credentials');

await mkdir(fixtureHeaders, { recursive: true });
await writeFile(path.join(fixtureHeaders, 'headers.json'), JSON.stringify({ version: 1, migrationComplete: true, entries: {} }));
const delay = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const portServer = createServer();

await new Promise((resolve) => portServer.listen(0, '127.0.0.1', resolve));
const port = portServer.address().port;

await new Promise((resolve) => portServer.close(resolve));
const base = `http://127.0.0.1:${port}`;
/** Cookie header of the administrator session, for API calls made from Node. */
let adminCookie = '';
const api = (target, init = {}) => fetch(base + target, { ...init, headers: { ...init.headers, Cookie: adminCookie } });
const sessionCookie = async (context) => (await context.cookies()).filter((cookie) => cookie.name === 'manga_session');
const signIn = async (target, username, password, english = false) => {
  const action = english ? 'Sign in' : 'Entrar';

  await target.getByRole('heading', { name: action, exact: true }).waitFor();
  await target.getByLabel(english ? 'Username' : 'Nome de usuário', { exact: true }).fill(username);
  await target.locator('#login-password').fill(password);
  await target.getByRole('button', { name: action, exact: true }).click();
};
/** An uncompressed ZIP, as the processor writes CBZs (stored entries in manifest order). */
const storedZip = (entries) => {
  const parts = [];
  const directory = [];
  let offset = 0;

  for (const [name, data] of entries) {
    const file = Buffer.from(name);
    const crc = crc32(data);
    const local = Buffer.alloc(30);

    local.writeUInt32LE(0x04034b50, 0);
    local.writeUInt16LE(20, 4);
    local.writeUInt16LE(0x21, 12);
    local.writeUInt32LE(crc, 14);
    local.writeUInt32LE(data.length, 18);
    local.writeUInt32LE(data.length, 22);
    local.writeUInt16LE(file.length, 26);
    parts.push(local, file, data);
    const central = Buffer.alloc(46);

    central.writeUInt32LE(0x02014b50, 0);
    central.writeUInt16LE(20, 4);
    central.writeUInt16LE(20, 6);
    central.writeUInt16LE(0x21, 14);
    central.writeUInt32LE(crc, 16);
    central.writeUInt32LE(data.length, 20);
    central.writeUInt32LE(data.length, 24);
    central.writeUInt16LE(file.length, 28);
    central.writeUInt32LE(offset, 42);
    directory.push(central, file);
    offset += local.length + file.length + data.length;
  }

  const centralDirectory = Buffer.concat(directory);
  const end = Buffer.alloc(22);

  end.writeUInt32LE(0x06054b50, 0);
  end.writeUInt16LE(entries.length, 8);
  end.writeUInt16LE(entries.length, 10);
  end.writeUInt32LE(centralDirectory.length, 12);
  end.writeUInt32LE(offset, 16);

  return Buffer.concat([...parts, centralDirectory, end]);
};
const sha256 = (data) => createHash('sha256').update(data).digest('hex');
/** Mocks a pending verification for the reader routes of [target]. */
const mockVerification = async (target) => {
  const verification = { verificationId: 'fixture-verification', state: 'WAITING_FOR_HUMAN', expiresAt: Date.now() + 10 * 60_000 };

  await target.route('**/api/reader/chapters?**', (route) =>
    route.fulfill({ status: 409, contentType: 'application/json', body: JSON.stringify({ code: 'VERIFICATION_REQUIRED', verification }) }),
  );
  await target.route('**/api/reader/verifications/**', (route) =>
    route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(verification) }),
  );

  return async () => {
    await target.unroute('**/api/reader/chapters?**');
    await target.unroute('**/api/reader/verifications/**');
  };
};

try {
  const statsPath = path.join(owned, 'source-stats.json');
  const controlPath = path.join(owned, 'source-control.json');

  await writeFile(controlPath, '{}');
  const sourceStats = async () => JSON.parse(await readFile(statsPath, 'utf8'));

  await storeControlledSource(project, path.join(owned, 'business'), { control: controlPath, stats: statsPath });
  const serverArguments = [
    '--manga.scheduler-enabled=false',
    '--manga.sqlite.migration-locations=classpath:db/migration,filesystem:' +
      path.join(project, 'backend/server/src/test/resources/db/ui-smoke').replaceAll('\\', '/'),
  ];
  let backend = launchBackend(project, owned, port, serverArguments);

  children.push(backend.child);
  await backend.waitUntilReady();
  const chrome = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe';
  const executablePath = process.env.MANGA_BROWSER_EXECUTABLE || (process.platform === 'win32' && existsSync(chrome) ? chrome : undefined);

  browser = await chromium.launch({
    headless: true,
    ...(executablePath ? { executablePath } : {}),
  });
  const cspViolations = watchContentSecurity(browser);
  const context = await browser.newContext({
    viewport: { width: 1440, height: 1000 },
    locale: 'pt-BR',
  });
  const page = await context.newPage();
  const pauseRequest = async (pattern, response) => {
    let release;
    const gate = new Promise((resolve) => {
      release = resolve;
    });
    const handler = async (route) => {
      await gate;

      if (response) {
        await route.fulfill(response);
      } else {
        await route.continue();
      }
    };

    await page.route(pattern, handler);

    return async () => {
      release();
      await page.unroute(pattern, handler);
    };
  };
  const errors = [];
  const foreignRequests = [];
  const injectedOrigins = new Set();

  page.on('pageerror', (error) => errors.push(error.message));
  page.on('request', (request) => {
    if (!request.url().startsWith(base) && !request.url().startsWith('data:') && !request.url().startsWith('blob:')) {
      const url = new URL(request.url());

      // The host's antivirus injects these requests; never record its per-session URLs.
      if (url.hostname === 'gc.kis.v2.scr.kaspersky-labs.com') {
        injectedOrigins.add(url.origin);
      } else {
        foreignRequests.push(url.origin);
      }
    }
  });
  let sseInterrupted = false;

  await page.route('**/api/events', (route) => {
    if (!sseInterrupted) {
      sseInterrupted = true;

      return route.abort();
    }

    return route.continue();
  });
  await page.goto(`${base}/downloads`);
  await page.getByRole('heading', { name: 'Crie o administrador', exact: true }).waitFor();
  assert.equal(new URL(page.url()).pathname, '/setup');
  assert.equal((await (await fetch(`${base}/api/library`)).json()).code, 'SETUP_REQUIRED');
  await page.getByLabel('Nome de usuário', { exact: true }).fill('Admin');
  const setupPassword = page.locator('#setup-password');

  assert.equal(await setupPassword.getAttribute('type'), 'password');
  await setupPassword.pressSequentially('12345');
  // The strength meter follows the typed value but never decides; only the minimum length does.
  await page.locator('.p-password-overlay').getByText('Fraca', { exact: true }).waitFor();
  await page.getByRole('button', { name: 'Mostrar senha' }).first().focus();
  await page.keyboard.press('Enter');
  await page.locator('#setup-password[type="text"]').waitFor();
  assert.equal(await setupPassword.inputValue(), '12345');
  await page.getByRole('button', { name: 'Ocultar senha' }).first().click();
  await page.locator('#setup-password[type="password"]').waitFor();
  // Creating is offered only for a valid form; the repeated password is checked here only.
  const createAdmin = page.getByRole('button', { name: 'Criar administrador' });

  await page.locator('#setup-password-confirmation').fill('12345');
  assert.equal(await createAdmin.isDisabled(), true);
  await setupPassword.fill('123456');
  const setupHeight = async () => (await page.locator('.auth-panel').boundingBox()).height;
  const heightBefore = await setupHeight();

  await page.locator('#setup-password-confirmation').fill('1234567');
  await page.getByText('As senhas não coincidem.', { exact: true }).waitFor();
  // Error lines are reserved, so a message never grows the form.
  assert.equal(await setupHeight(), heightBefore);
  assert.equal(await createAdmin.isDisabled(), true);
  assert.equal((await (await fetch(`${base}/api/setup`)).json()).required, true);
  await page.locator('#setup-password-confirmation').fill('123456');
  assert.equal(await createAdmin.isDisabled(), false);
  await page.getByRole('button', { name: 'Criar administrador' }).click();
  await page.getByRole('heading', { name: 'A biblioteca está vazia' }).waitFor();
  const [adminSession] = await sessionCookie(context);

  assert.ok(adminSession.httpOnly && adminSession.sameSite === 'Strict' && adminSession.path === '/');
  adminCookie = `${adminSession.name}=${adminSession.value}`;
  assert.equal((await (await fetch(`${base}/api/setup`)).json()).required, false);
  assert.equal(new URL(page.url()).pathname, '/my-library');
  await page.screenshot({
    path: path.join(artifacts, 'desktop-library-empty.png'),
    fullPage: true,
  });
  // A runner of another version blocks the whole application with one explanation.
  let runnerIncompatible = true;
  let loadingGate;

  await page.route('**/api/runtime/compatibility', async (route) => {
    await loadingGate;

    return runnerIncompatible
      ? route.fulfill({
          contentType: 'application/json',
          body: '{"state":"INCOMPATIBLE","code":"RUNNER_CONTRACT_VIOLATION"}',
        })
      : route.continue();
  });
  await page.goto(`${base}/downloads`);
  await page.getByRole('heading', { name: 'Serviço de fontes incompatível' }).waitFor();
  assert.equal(new URL(page.url()).pathname, '/runtime-incompatible');
  assert.equal(await page.getByRole('link', { name: 'Minha biblioteca', exact: true }).count(), 0);
  await page.getByText('Código: RUNNER_CONTRACT_VIOLATION', { exact: true }).waitFor();
  await page.screenshot({
    path: path.join(artifacts, 'desktop-runtime-incompatible.png'),
    fullPage: true,
  });
  await page.goto(`${base}/settings`);
  await page.getByRole('heading', { name: 'Serviço de fontes incompatível' }).waitFor();
  const checkAgain = page.getByRole('button', { name: 'Verificar novamente' });
  const spinner = checkAgain.locator('svg[lucideLoaderCircle][aria-hidden="true"]');

  for (const reducedMotion of ['no-preference', 'reduce']) {
    await page.emulateMedia({ reducedMotion });
    const { promise, resolve } = Promise.withResolvers();

    loadingGate = promise;

    try {
      await checkAgain.click();
      await spinner.waitFor();
      const animation = await spinner.evaluate((icon) => window.getComputedStyle(icon).animationName);

      assert.equal(animation, reducedMotion === 'reduce' ? 'none' : 'spin');
    } finally {
      loadingGate = undefined;
      resolve();
    }

    await spinner.waitFor({ state: 'hidden' });
  }

  await page.emulateMedia({ reducedMotion: 'no-preference' });
  runnerIncompatible = false;
  await checkAgain.click();
  // Recovery returns to the screen that was requested while blocked.
  await page.waitForURL((url) => url.pathname === '/settings');
  await page.unroute('**/api/runtime/compatibility');
  await page.getByRole('link', { name: 'Downloads', exact: false }).first().click();
  await page.getByRole('heading', { name: 'Sua próxima história começa aqui' }).waitFor();
  await page.getByText('Conectado', { exact: true }).waitFor({ timeout: 15000 });
  await page.screenshot({ path: path.join(artifacts, 'desktop-empty.png'), fullPage: true });
  await page.getByRole('link', { name: /Configurações/ }).click();
  const settingsNav = page.getByRole('navigation', { name: 'Seções das configurações do servidor' });
  const settingsLink = (name) => settingsNav.getByRole('link', { name, exact: true });
  const cbz = page.getByRole('checkbox', { name: /Salvar como CBZ/ });
  const split = page.getByRole('checkbox', { name: /Dividir imagens compridas/ });

  const saveSettings = page.getByRole('button', { name: 'Salvar', exact: true });
  const settingsWrites = [];
  const captureSettingsWrite = (request) => {
    const pathname = new URL(request.url()).pathname;

    if (['PUT', 'PATCH', 'DELETE'].includes(request.method()) && /^\/api\/(settings|automation)\b/.test(pathname)) {
      settingsWrites.push(pathname);
    }
  };

  page.on('request', captureSettingsWrite);
  await saveSettings.waitFor();
  assert.equal(
    await page
      .locator('.settings-content')
      .getByRole('button', { name: /^Salvar/ })
      .count(),
    1,
  );
  const desktopSave = await saveSettings.boundingBox();

  assert.ok(desktopSave && desktopSave.height >= 44);
  assert.equal(await cbz.isChecked(), true);
  assert.equal(await split.isChecked(), true);
  await page.getByLabel('Fontes ao mesmo tempo').fill('3');
  await page.getByLabel('Páginas ao mesmo tempo').fill('5');
  await page.getByLabel('Altura-alvo das partes').fill('2048');
  await cbz.uncheck();
  assert.equal(await split.isChecked(), true);
  await split.uncheck();
  const importFiles = page.locator('#import-files-limit');

  await importFiles.fill('250');
  await importFiles.press('Enter');
  assert.deepEqual(settingsWrites, []);

  let releaseSave;
  const pendingSave = new Promise((resolve) => {
    releaseSave = resolve;
  });

  await page.route('**/api/settings/pages/downloads', async (route) => {
    await pendingSave;
    await route.continue();
  });

  try {
    await saveSettings.focus();
    await Promise.all([page.waitForRequest('**/api/settings/pages/downloads'), page.keyboard.press('Enter')]);
    await page.waitForFunction(() => document.querySelector('[data-save-bar]')?.disabled);
    await page.keyboard.press('Enter');
    assert.deepEqual(settingsWrites, ['/api/settings/pages/downloads']);
  } finally {
    releaseSave();
  }

  await page.getByText('Configurações salvas.', { exact: true }).waitFor();
  await page.unroute('**/api/settings/pages/downloads');
  await page.reload();
  await page.getByRole('heading', { name: 'Configurações do servidor', exact: true }).waitFor();
  assert.equal(await cbz.isChecked(), false);
  assert.equal(await split.isChecked(), false);
  assert.equal(await page.getByLabel('Fontes ao mesmo tempo').inputValue(), '3');
  assert.equal(await page.getByLabel('Páginas ao mesmo tempo').inputValue(), '5');
  assert.equal(await importFiles.inputValue(), '250');
  assert.equal(await settingsLink('Downloads e importação').getAttribute('aria-current'), 'page');
  assert.ok(
    await page.locator('.settings-content').evaluate((content) => {
      const panels = [...content.querySelectorAll('app-download-output-settings .panel, app-import-settings .panel')];
      const edges = content.getBoundingClientRect();

      return (
        panels.length === 3 &&
        panels.every((panel) => {
          const box = panel.getBoundingClientRect();

          return Math.abs(box.left - edges.left) < 2 && Math.abs(box.right - edges.right) < 2;
        })
      );
    }),
  );
  await settingsLink('Catálogo e repositórios').focus();
  await page.keyboard.press('Enter');
  await page.waitForURL((url) => url.searchParams.get('page') === 'catalog');
  await page.waitForFunction(() => document.activeElement?.id === 'settings-page-title');
  await page.goBack();
  await page.getByRole('heading', { name: 'Downloads e importação', exact: true }).waitFor();
  await page.goForward();
  await page.getByRole('heading', { name: 'Catálogo e repositórios', exact: true }).waitFor();
  assert.equal(await page.getByLabel('Validade das buscas (minutos)').inputValue(), '30');
  assert.equal(await page.getByLabel('Validade dos detalhes e capítulos (minutos)').inputValue(), '30');
  await page.getByLabel('Validade das buscas (minutos)').fill('10');
  await page.getByLabel('Validade dos detalhes e capítulos (minutos)').fill('45');
  await page.getByRole('button', { name: 'Salvar', exact: true }).click();
  await page.getByText('Configurações salvas.', { exact: true }).waitFor();
  await page.reload();
  await page.getByRole('heading', { name: 'Configurações do servidor', exact: true }).waitFor();
  assert.equal(await page.getByLabel('Validade das buscas (minutos)').inputValue(), '10');
  assert.equal(await page.getByLabel('Validade dos detalhes e capítulos (minutos)').inputValue(), '45');
  await page.getByLabel('Validade das buscas (minutos)').fill('153722867280912');
  await page.getByRole('button', { name: 'Salvar', exact: true }).click();
  await page.getByText('Configurações salvas.', { exact: true }).waitFor();
  assert.equal((await (await api(`/api/settings/catalog-cache`)).json()).searchTtlMinutes, 153_722_867_280_912);
  await page.getByLabel('Validade das buscas (minutos)').fill('10');
  await page.getByRole('button', { name: 'Salvar', exact: true }).click();
  await page.getByText('Configurações salvas.', { exact: true }).waitFor();
  // Solver concurrency: persisted only when valid (1..8), confirmed after the server saves it.
  await settingsLink('Runner').click();
  const solverLimit = page.getByLabel('Resoluções simultâneas', { exact: true });
  const saveSolver = page.getByRole('button', { name: 'Salvar', exact: true });

  assert.equal(await solverLimit.inputValue(), '1');
  await solverLimit.fill('9');
  await saveSolver.click();
  await page.getByText('Informe um número inteiro de 1 a 8.', { exact: true }).waitFor();
  assert.equal((await (await api(`/api/settings/challenge-solver`)).json()).maxConcurrent, 1);
  await solverLimit.fill('2');
  await saveSolver.click();
  await page.getByText('Configurações salvas.', { exact: true }).waitFor();
  await page.reload();
  await page.getByRole('heading', { name: 'Configurações do servidor', exact: true }).waitFor();
  assert.equal(await solverLimit.inputValue(), '2');
  // Solvers are optional: the page says what changes without one, and an empty list saves.
  await page.getByText('Sem nenhum solver ativo, as verificações vão direto para uma pessoa em Verificações.', { exact: true }).waitFor();
  const saveRunner = async () => {
    const [response] = await Promise.all([
      page.waitForResponse((answer) => answer.request().method() === 'PUT' && answer.url().includes('/api/settings/')),
      saveSolver.click(),
    ]);

    assert.equal(response.status(), 200);
  };

  const savedSolvers = async () => (await (await api(`/api/settings/runner`)).json()).solvers.map(({ name, enabled }) => [name, enabled]);
  const solverEntry = (position) => page.getByRole('group', { name: `Solver ${position}`, exact: true });

  for (const [position, name, address] of [
    [1, 'FlareSolverr', 'http://flaresolverr:8191'],
    [2, 'trawl', 'http://flaresolverr:8191/v1'],
  ]) {
    await page.getByRole('button', { name: 'Adicionar solver', exact: true }).click();
    await solverEntry(position).getByLabel('Nome', { exact: true }).fill(name);
    await solverEntry(position).getByLabel('Endereço', { exact: true }).fill(address);
  }

  // The refused entry says why, and nothing of the page is saved.
  await saveSolver.click();
  await solverEntry(2).getByText('Já existe um solver com esse nome ou endereço.', { exact: true }).waitFor();
  assert.deepEqual(await savedSolvers(), []);
  await solverEntry(2).getByLabel('Endereço', { exact: true }).fill('http://trawl:8191');
  // A new solver is a trawl for everything; the other type offers no checks of the site itself.
  const uses = (position) => solverEntry(position).getByRole('group', { name: 'Usar para', exact: true }).getByRole('checkbox');

  assert.equal(await uses(1).count(), 3);
  await solverEntry(1).getByLabel('Tipo', { exact: true }).selectOption({ label: 'Compatível com FlareSolverr' });
  assert.equal(await uses(1).count(), 2);
  await solverEntry(1).getByText('Este tipo não passa por verificações do próprio site', { exact: false }).waitFor();
  // Pages depend on the challenges, and a solver needs at least one use.
  await solverEntry(1).getByLabel('Desafios do Cloudflare', { exact: true }).focus();
  await page.keyboard.press('Space');
  await page.waitForFunction(
    (element) => element.disabled && !element.checked,
    await solverEntry(1).getByLabel('Entregar páginas', { exact: true }).elementHandle(),
  );
  await saveSolver.click();
  await solverEntry(1).getByText('Marque ao menos um uso que este tipo atende.', { exact: false }).waitFor();
  assert.deepEqual(await savedSolvers(), []);
  await solverEntry(1).getByLabel('Desafios do Cloudflare', { exact: true }).check();
  await solverEntry(1).getByLabel('Entregar páginas', { exact: true }).check();
  await saveRunner();
  assert.deepEqual(
    (await (await api(`/api/settings/runner`)).json()).solvers.map(({ service, scopes }) => [service, scopes]),
    [
      ['FLARESOLVERR', ['CHALLENGES', 'PAGES']],
      ['TRAWL', ['CHALLENGES', 'PAGES', 'SITE_CHECKS']],
    ],
  );
  assert.deepEqual(await savedSolvers(), [
    ['FlareSolverr', true],
    ['trawl', true],
  ]);
  // The order changes by keyboard and stays after a reload.
  await solverEntry(2).getByRole('button', { name: 'Subir', exact: true }).focus();
  await page.keyboard.press('Enter');

  // The entries keep their names by position, so wait for the new order before changing one of them.
  while ((await solverEntry(2).getByLabel('Nome', { exact: true }).inputValue()) !== 'FlareSolverr') {
    await delay(50);
  }

  await solverEntry(2).getByLabel('Ativo', { exact: true }).uncheck();
  await saveRunner();
  await page.reload();
  await page.getByRole('heading', { name: 'Configurações do servidor', exact: true }).waitFor();
  assert.equal(await solverEntry(1).getByLabel('Nome', { exact: true }).inputValue(), 'trawl');
  assert.deepEqual(await savedSolvers(), [
    ['trawl', true],
    ['FlareSolverr', false],
  ]);

  for (const position of [2, 1]) {
    await solverEntry(position).getByRole('button', { name: 'Remover', exact: true }).click();
  }

  await saveRunner();
  assert.deepEqual(await savedSolvers(), []);
  await page.getByRole('button', { name: 'Reiniciar runner', exact: true }).click();
  const restart = page.getByRole('alertdialog', { name: 'Reiniciar o runner?' });

  await restart.getByRole('button', { name: 'Cancelar', exact: true }).click();
  await restart.waitFor({ state: 'hidden' });
  await page.goto(`${base}/settings?page=backup#restore`);
  await page.waitForURL((url) => url.searchParams.get('page') === 'backup' && url.hash === '#restore');
  await page.waitForFunction(() => document.activeElement?.id === 'restore');
  await page.locator('#restore a[href="/restore"]').click();
  await page.getByRole('button', { name: 'Voltar para Backup', exact: true }).click();
  await page.waitForURL((url) => url.searchParams.get('page') === 'backup' && url.hash === '#restore');
  await page.waitForFunction(() => document.activeElement?.id === 'restore');
  await page.locator('nav.backup-section-links a[href$="#automatic"]').click();
  await page.waitForFunction(() => document.activeElement?.id === 'automatic');
  await page.setViewportSize({ width: 390, height: 844 });
  const sectionsMenu = page.getByRole('button', { name: /^Seções/ });

  assert.equal(await sectionsMenu.getAttribute('aria-expanded'), 'false');
  await sectionsMenu.click();
  await settingsLink('Downloads e importação').click();
  await page.waitForFunction(() => document.activeElement?.id === 'settings-page-title');
  assert.equal(await sectionsMenu.getAttribute('aria-expanded'), 'false');
  assert.equal(await page.evaluate(() => document.documentElement.scrollWidth === document.documentElement.clientWidth), true);
  const sourcesBox = await page.getByLabel('Fontes ao mesmo tempo').boundingBox();
  const pagesBox = await page.getByLabel('Páginas ao mesmo tempo').boundingBox();

  assert.ok(sourcesBox && pagesBox && pagesBox.y > sourcesBox.y);
  const mobileSave = await saveSettings.boundingBox();
  const mobileContent = await page.locator('.settings-content').boundingBox();

  assert.ok(mobileSave && mobileSave.height >= 44 && mobileContent && Math.abs(mobileSave.width - mobileContent.width) < 2);
  await page.setViewportSize({ width: 1440, height: 1000 });

  // Reloading or navigating away discards drafts without writing either compatibility endpoint.
  settingsWrites.length = 0;
  await settingsLink('Biblioteca').click();
  const nsfw = page.locator('#propagate-source-nsfw');
  const switchNsfw = page.locator('label[for="propagate-source-nsfw"]');

  await nsfw.waitFor();
  const initialNsfw = await nsfw.isChecked();

  await switchNsfw.click();
  assert.equal(await nsfw.isChecked(), !initialNsfw);
  await page.reload();
  await nsfw.waitFor();
  assert.equal(await nsfw.isChecked(), initialNsfw);
  await switchNsfw.click();

  await settingsLink('Integrações').click();
  const opds = page.locator('#opds-allowed');
  const switchOpds = page.locator('label[for="opds-allowed"]');

  await opds.waitFor();
  const initialOpds = await opds.isChecked();

  await switchOpds.click();
  assert.equal(await opds.isChecked(), !initialOpds);
  await settingsLink('Biblioteca').click();
  await nsfw.waitFor();
  assert.equal(await nsfw.isChecked(), initialNsfw);
  assert.deepEqual(settingsWrites, []);
  await switchNsfw.click();
  await saveSettings.click();
  await page.getByText('Configurações salvas.', { exact: true }).waitFor();

  await settingsLink('Integrações').click();
  await opds.waitFor();
  assert.equal(await opds.isChecked(), initialOpds);
  await switchOpds.click();
  await saveSettings.click();
  await page.getByText('Configurações salvas.', { exact: true }).waitFor();
  assert.deepEqual(settingsWrites, ['/api/settings/pages/library', '/api/settings/pages/integrations']);
  await page.reload();
  await opds.waitFor();
  assert.equal(await opds.isChecked(), !initialOpds);
  assert.equal(
    (
      await api('/api/settings/opds', {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ allowed: initialOpds }),
      })
    ).status,
    200,
  );
  page.off('request', captureSettingsWrite);
  const maintenanceRun = {
    id: 'settings-maintenance-fixture',
    kind: 'IMAGE_FORMAT',
    format: 'WEBP',
    quality: 80,
    sourceFormats: ['PNG'],
    target: null,
    categoryIds: [],
    state: 'RUNNING',
    total: 3,
    converted: 1,
    already: 0,
    failed: 0,
    remaining: 2,
    revision: 1,
    startedAt: Date.now(),
    finishedAt: null,
    requestedBy: null,
    current: {
      downloadId: 'download-fixture',
      workTitle: 'Fixture de manutenção',
      chapterTitle: 'Capítulo 2',
      filesDone: 1,
      filesTotal: 5,
    },
  };
  const maintenanceEndpoint = '**/api/automation/chapter-maintenance';

  await page.route(maintenanceEndpoint, (route) => route.fulfill({ json: { imageFormat: maintenanceRun, container: null } }));
  await settingsLink('Armazenamento e manutenção').click();
  const currentConversion = page.getByText('Fixture de manutenção', { exact: false });

  await currentConversion.waitFor();
  await settingsLink('Diagnóstico').click();
  const buffer = page.locator('#log-buffer-size');

  await buffer.fill('8');
  await page.locator('app-log-settings [data-save-bar]').click();
  await page.locator('app-log-settings [role="status"]').waitFor();
  await page.reload();
  assert.equal(await buffer.inputValue(), '8');
  await page.getByRole('link', { name: 'Abrir logs', exact: true }).click();
  await page.waitForURL((url) => url.pathname === '/logs');
  await page.goBack();
  await page.goBack();
  await currentConversion.waitFor();
  await page.unroute(maintenanceEndpoint);
  const checkNavigation = async (currentPage, role) => {
    const personal = ['/history', '/my-categories', '/preferences'];
    const curated = role !== 'reader';
    const curation = curated
      ? ['/server-categories', '/server-library', '/downloads', '/import/chapters', '/interventions', '/library-update-errors']
      : [];
    const administration = role === 'admin' ? ['/users', '/logs', '/settings'] : [];
    const primary = ['/my-library', '/updates', '/history'];
    const destinations = (selector) => currentPage.locator(selector).evaluateAll((links) => links.map((link) => link.getAttribute('href')));

    assert.deepEqual(await destinations('.sidebar nav a'), [
      ...primary,
      ...personal.slice(1),
      ...(curated ? ['/sources'] : []),
      ...curation,
      ...administration,
    ]);
    const viewport = currentPage.viewportSize();

    await currentPage.setViewportSize({ width: 390, height: 844 });
    assert.deepEqual(await destinations('.mobile-nav > a'), [...primary, ...(curated ? ['/sources'] : [])]);
    const alignment = await currentPage.locator('.mobile-nav > a, .mobile-more-button').evaluateAll((items) =>
      items.map((item) => ({
        height: item.getBoundingClientRect().height,
        iconTop: item.querySelector('svg').getBoundingClientRect().top,
        labelTop: item.lastElementChild.getBoundingClientRect().top,
      })),
    );

    assert.deepEqual(alignment, Array(alignment.length).fill(alignment[0]), 'mobile controls align with two-line labels');
    const more = currentPage.getByRole('button', { name: 'Mais', exact: true });

    await more.click();
    await currentPage.locator('.mobile-more-dialog[open]').waitFor();
    assert.deepEqual(await destinations('.mobile-more-links a'), [...personal, ...curation, ...administration]);
    assert.equal(await currentPage.locator('.mobile-more-links hr').count(), Number(curated) + Number(role === 'admin'));
    await currentPage.keyboard.press('Escape');
    await currentPage.locator('.mobile-more-dialog[open]').waitFor({ state: 'detached' });
    await currentPage.setViewportSize(viewport);
  };

  await checkNavigation(page, 'admin');
  await page.getByRole('link', { name: 'Fontes', exact: true }).click();
  await page.getByRole('navigation', { name: 'Gerenciamento de fontes' }).getByRole('link', { name: 'Fontes', exact: true }).click();
  await page.getByRole('button', { name: 'Configurar' }).click();
  const preference = page.getByRole('checkbox', { name: 'Alternative title', exact: true });

  await preference.check();
  await page.getByRole('button', { name: 'Salvar preferências' }).click();
  await page.getByText('Preferências salvas.', { exact: true }).waitFor();
  await preference.uncheck();
  await page.getByRole('button', { name: 'Salvar preferências' }).click();
  await page.getByText('Preferências salvas.', { exact: true }).waitFor();
  // Identity options appear only once the source has a session, which the runner opens when it
  // first loads the source; nothing above has used it yet. Reading its filters loads it, and
  // "Atualizar fontes" brings the new session into the page, as the page's notice tells a user.
  assert.equal((await api('/api/sources/test.kotlin/filters')).status, 200);
  await page.getByRole('button', { name: 'Atualizar fontes', exact: true }).click();
  const ownUserAgent = page.getByLabel('User-Agent próprio (opcional)', { exact: true });
  const identityStatus = (text) => page.getByRole('status').filter({ hasText: text });

  await identityStatus('Esta fonte usa o User-Agent compartilhado').waitFor();
  await ownUserAgent.fill('UITest/1');
  await page.getByLabel('Origem dos cookies (opcional)').fill('https://fixture.invalid');
  await page.getByLabel('Cookies iniciais (opcional)').fill('private-ui=value; Path=/; Secure');
  await page.getByRole('button', { name: 'Aplicar identidade' }).click();
  await page.getByText('Identidade aplicada.', { exact: false }).waitFor();
  assert.equal(await page.getByLabel('Cookies iniciais (opcional)').inputValue(), '');
  // A User-Agent of its own skips the solvers; applying an empty one shares the verification browser's again.
  await identityStatus('Esta fonte usa um User-Agent próprio').waitFor();
  await ownUserAgent.fill('');
  await page.getByRole('button', { name: 'Aplicar identidade' }).click();
  await identityStatus('Esta fonte usa o User-Agent compartilhado').waitFor();
  // Pages through a solver are off until an administrator turns them on; the switch saves by itself.
  const delivery = page.getByRole('checkbox', { name: 'Receber páginas pelo solver quando o site recusar o servidor' });
  const deliveryAllowed = async () => (await (await api('/api/sources/test.kotlin/page-delivery')).json()).allowed;

  assert.equal(await delivery.isChecked(), false);

  for (const allowed of [true, false]) {
    await Promise.all([
      page.waitForResponse((answer) => answer.request().method() === 'PUT' && answer.url().endsWith('/page-delivery')),
      delivery.setChecked(allowed),
    ]);
    assert.equal(await deliveryAllowed(), allowed);
  }

  let failedFilters = false;

  await page.route('**/api/sources/test.kotlin/filters', (route) => {
    if (!failedFilters) {
      failedFilters = true;

      return route.fulfill({
        status: 502,
        contentType: 'application/json',
        body: '{"code":"RUNTIME_UNAVAILABLE"}',
      });
    }

    return route.continue();
  });
  await page.getByRole('navigation', { name: 'Navegação principal' }).getByRole('link', { name: 'Fontes', exact: true }).click();
  // Discovery starts in global mode: blank text cannot be sent and source filters stay hidden.
  assert.equal(await page.getByLabel('Fonte', { exact: true }).inputValue(), '');
  assert.equal(await page.getByRole('button', { name: 'Buscar', exact: true }).isDisabled(), true);
  await page.getByText('Digite um título para buscar.', { exact: true }).waitFor();
  assert.equal(await page.getByLabel('Order', { exact: true }).count(), 0);
  await page.getByLabel('Buscar mangá').fill('   ');
  assert.equal(await page.getByRole('button', { name: 'Buscar', exact: true }).isDisabled(), true);
  await page.getByLabel('Buscar mangá').fill('Wire');
  await page.getByRole('button', { name: 'Buscar', exact: true }).click();
  const globalRow = page.getByRole('region', { name: 'Resultados de Kotlin consumer fixture' });

  const resultPath = '/search/test.kotlin/9007199254740993';
  const globalResult = globalRow.getByRole('link', { name: /Wire round trip/ });

  await globalResult.waitFor();
  assert.equal(await globalResult.getAttribute('href'), resultPath);
  const [detailsTab] = await Promise.all([context.waitForEvent('page'), globalResult.click({ modifiers: ['ControlOrMeta'] })]);

  await detailsTab.waitForURL(`${base}${resultPath}`);
  await detailsTab.getByRole('heading', { name: 'Wire round trip', exact: true }).waitFor();
  await detailsTab.close();
  await page.getByRole('heading', { name: 'Kotlin consumer fixture', exact: true }).waitFor();
  assert.equal(new URL(page.url()).search, '?query=Wire');
  await page.screenshot({
    path: path.join(artifacts, 'desktop-global-search.png'),
    fullPage: true,
  });
  // A row fails on its own with a typed timeout and recovers through its own retry.
  await page.route(
    '**/api/catalog/test.kotlin/search',
    (route) =>
      route.fulfill({
        status: 504,
        contentType: 'application/json',
        body: '{"code":"CHALLENGE_SOLVER_TIMEOUT"}',
      }),
    { times: 1 },
  );
  const rowBody = page.locator('app-source-result-row .row-body').first();
  const rowHeight = await rowBody.evaluate((element) => element.offsetHeight);

  await page.getByRole('button', { name: 'Atualizar resultados de Kotlin consumer fixture' }).click();
  await page.getByRole('alert').filter({ hasText: 'O tempo de espera pela verificação automática da fonte esgotou.' }).waitFor();
  assert.equal(await rowBody.evaluate((element) => element.offsetHeight), rowHeight);
  await page.getByRole('button', { name: 'Tentar novamente', exact: true }).click();
  await globalResult.waitFor();
  await page.getByLabel('Fonte', { exact: true }).selectOption('test.kotlin');
  await page.getByText('Não foi possível carregar os filtros.', { exact: false }).waitFor();
  await page.getByLabel('Buscar mangá').fill('Wire');
  await page.getByRole('button', { name: 'Buscar', exact: true }).click();
  const sourceResult = page.getByRole('link', { name: /Wire round trip/ });

  await sourceResult.waitFor();
  assert.equal(await sourceResult.getAttribute('href'), resultPath);
  await page.waitForFunction(() => [...document.querySelectorAll('.manga-card img')].some((image) => image.naturalWidth > 0));
  await page.getByRole('button', { name: 'Tentar filtros novamente' }).click();
  await page.getByLabel('Order', { exact: true }).waitFor();
  const cachedSearchCount = (await sourceStats()).search;

  await page.getByRole('button', { name: 'Buscar', exact: true }).click();
  await sourceResult.waitFor();
  assert.equal((await sourceStats()).search, cachedSearchCount);
  const resumeSearch = await pauseRequest('**/api/catalog/test.kotlin/search');

  await page.getByRole('button', { name: 'Atualizar resultados da busca' }).click();
  await page.getByRole('status', { name: 'Atualizando resultados da busca…' }).waitFor();
  assert.equal(await sourceResult.count(), 0);
  await page.screenshot({
    path: path.join(artifacts, 'desktop-skeleton-results.png'),
    fullPage: true,
  });
  await resumeSearch();
  await page.getByText('Catálogo atualizado.', { exact: true }).waitFor();
  assert.equal((await sourceStats()).search, cachedSearchCount + 1);
  await sourceResult.click();
  assert.equal(
    await page.getByRole('link', { name: 'Abrir mangá no site da fonte', exact: true }).getAttribute('href'),
    'https://fixture.invalid/manga',
  );
  await page.getByRole('button', { name: 'Mais ações para 1', exact: true }).click();
  const externalChapter = page.getByRole('menuitem', { name: 'Abrir no site externo', exact: true }).locator('a');

  assert.equal(await externalChapter.getAttribute('href'), 'https://fixture.invalid/1');
  const chapterActions = page.getByRole('menu', { name: 'Mais ações para 1' });

  await chapterActions.press('Escape');
  await chapterActions.waitFor({ state: 'hidden' });
  await page.waitForFunction(() => document.querySelector('.manga-art.large img')?.naturalWidth > 0);
  await page.screenshot({ path: path.join(artifacts, 'desktop-details.png'), fullPage: true });
  assert.equal(await page.locator('.details-heading h2 + app-refresh-button').count(), 1);
  assert.equal(await page.locator('.chapter-toolbar h3 app-refresh-button').count(), 1);
  const beforeMetadata = await sourceStats();

  await writeFile(controlPath, '{"title":"Updated metadata","emptyChapters":true}');
  const resumeMetadata = await pauseRequest('**/api/catalog/test.kotlin/9007199254740993/details?forceRefresh=true&part=DETAILS');

  await page.getByRole('button', { name: 'Atualizar detalhes do mangá' }).click();
  await page.getByRole('status', { name: 'Atualizando detalhes do mangá…' }).waitFor();
  assert.equal(await page.locator('.chapter-list input[type=checkbox]').count(), 0);
  assert.equal(await page.locator('.chapter-row').count(), 1);
  assert.equal(await page.locator('.catalog-skeleton[data-kind="chapters"]').count(), 0);
  await page.emulateMedia({ reducedMotion: 'reduce' });
  assert.equal(
    await page
      .locator('.skeleton-block')
      .first()
      .evaluate((element) => window.getComputedStyle(element, '::after').animationName),
    'none',
  );
  await page.screenshot({
    path: path.join(artifacts, 'desktop-skeleton-details.png'),
    fullPage: true,
  });
  await page.emulateMedia({ reducedMotion: 'no-preference' });
  await resumeMetadata();
  await page.getByRole('heading', { name: 'Updated metadata', exact: true }).waitFor();
  assert.equal((await sourceStats()).mangaDetails, beforeMetadata.mangaDetails + 1);
  assert.equal((await sourceStats()).chapters, beforeMetadata.chapters);
  assert.equal(await page.locator('.chapter-row').count(), 1);
  await writeFile(controlPath, '{}');
  await page.getByRole('button', { name: 'Atualizar detalhes do mangá' }).click();
  await page.getByRole('heading', { name: 'Wire round trip', exact: true }).waitFor();
  assert.equal(await page.locator('.chapter-row').count(), 1);
  const beforeChapters = await sourceStats();
  const detailCount = (await sourceStats()).details;

  await writeFile(controlPath, '{"emptyChapters":true}');
  const resumeChapters = await pauseRequest('**/api/catalog/test.kotlin/9007199254740993/details?forceRefresh=true&part=CHAPTERS');

  await page.getByRole('button', { name: 'Atualizar lista de capítulos' }).click();
  await page.getByRole('status', { name: 'Atualizando lista de capítulos…' }).waitFor();
  await page.getByRole('heading', { name: 'Wire round trip', exact: true }).waitFor();
  assert.equal(await page.locator('.catalog-skeleton[data-kind="details"]').count(), 0);
  await page.screenshot({
    path: path.join(artifacts, 'desktop-skeleton-chapters.png'),
    fullPage: true,
  });
  await resumeChapters();
  await page.getByRole('status', { name: 'Atualizando lista de capítulos…' }).waitFor({ state: 'hidden' });
  assert.equal((await sourceStats()).details, detailCount + 1);
  assert.equal((await sourceStats()).mangaDetails, beforeChapters.mangaDetails);
  assert.equal((await sourceStats()).chapters, beforeChapters.chapters + 1);
  await page.getByRole('heading', { name: 'Wire round trip', exact: true }).waitFor();
  assert.equal(await page.locator('.chapter-row').count(), 0);
  assert.equal(await page.getByRole('button', { name: 'Fazer download', exact: true }).isEnabled(), false);
  await writeFile(controlPath, '{}');
  await page.getByRole('button', { name: 'Atualizar lista de capítulos' }).click();
  const downloadChapters = async () => {
    await page.getByRole('button', { name: 'Fazer download', exact: true }).click();
    await page.getByRole('menuitem', { name: 'Próximo capítulo', exact: true }).click();
  };

  await page.route('**/api/downloads', (route) =>
    route.request().method() === 'POST'
      ? route.fulfill({
          status: 502,
          contentType: 'application/json',
          body: '{"code":"RUNTIME_UNAVAILABLE"}',
        })
      : route.continue(),
  );
  await downloadChapters();
  await page.getByRole('alert').filter({ hasText: 'As fontes estão indisponíveis no momento.' }).waitFor();
  const changeBrowserLanguage = async (language) =>
    page.evaluate((value) => {
      Object.defineProperty(navigator, 'languages', { configurable: true, value: [value] });
      window.dispatchEvent(new Event('languagechange'));
    }, language);

  await changeBrowserLanguage('en-US');
  await page.getByRole('alert').filter({ hasText: 'Sources are currently unavailable.' }).waitFor();
  await page.getByRole('button', { name: 'Download', exact: true }).click();
  const englishDownloadMenu = page.getByRole('menu', { name: 'Download' });

  await englishDownloadMenu.getByRole('menuitem', { name: 'Next chapter', exact: true }).waitFor();
  await englishDownloadMenu.press('Escape');
  await englishDownloadMenu.waitFor({ state: 'hidden' });
  // Details live on their own route; a language change keeps the same work on screen.
  assert.equal(await page.getByRole('heading', { name: 'Wire round trip', exact: true }).count(), 1);
  await changeBrowserLanguage('pt-BR');
  await page.unroute('**/api/downloads');
  await downloadChapters();
  await page.getByText('1 capítulo(s) adicionado(s) à fila.', { exact: false }).waitFor();
  await page.getByRole('link', { name: /^Ver downloads/ }).click();
  await page.getByText('Pasta · Imagens inteiras', { exact: false }).waitFor();
  assert.equal(await page.locator('.job-title h3 a').count(), 0);
  assert.equal(await page.locator('.job-meta a').count(), 0);
  // A menu entry starts a clean search visit: no query, results or messages from earlier visits.
  const cleanSearch = async () => {
    await page.waitForURL('**/sources/search');
    await page.getByRole('heading', { name: 'Fontes', exact: true }).waitFor();
    assert.equal(await page.getByLabel('Buscar mangá').inputValue(), '');
    assert.equal(await sourceResult.count(), 0);
    assert.equal(await page.getByText('Catálogo atualizado.', { exact: true }).count(), 0);
    assert.equal(await page.getByRole('alert').count(), 0);
  };

  await page.getByRole('navigation', { name: 'Navegação principal' }).getByRole('link', { name: 'Fontes', exact: true }).click();
  await cleanSearch();
  // A query still pending when the user leaves is cancelled and cannot repopulate a new visit.
  let releaseLeft;
  const leftGate = new Promise((resolve) => {
    releaseLeft = resolve;
  });
  const leftHandler = async (route) => {
    await leftGate;
    await route.continue().catch(() => {});
  };

  await page.route('**/api/catalog/test.kotlin/search', leftHandler);
  await page.getByLabel('Buscar mangá').fill('Wire');
  await page.getByRole('button', { name: 'Buscar', exact: true }).click();
  await page.getByRole('status', { name: 'Atualizando resultados da busca…' }).waitFor();
  const cancelledSearch = page.waitForEvent('requestfailed', (request) => request.url().endsWith('/api/catalog/test.kotlin/search'));

  await page.getByRole('link', { name: 'Minha biblioteca', exact: true }).click();
  await page.waitForURL('**/my-library');
  await cancelledSearch;
  releaseLeft();
  await page.unroute('**/api/catalog/test.kotlin/search', leftHandler);
  await page.getByRole('navigation', { name: 'Navegação principal' }).getByRole('link', { name: 'Fontes', exact: true }).click();
  await cleanSearch();
  await page.getByLabel('Buscar mangá').fill('Wire');
  await page.getByRole('button', { name: 'Buscar', exact: true }).click();
  await globalResult.click();
  assert.equal(new URL(page.url()).pathname, '/sources/search');
  await page.setViewportSize({ width: 1440, height: 500 });
  const searchScroll = await page.evaluate(() => {
    window.scrollTo(0, 100);

    return window.scrollY;
  });

  assert.equal(await page.getByRole('button', { name: 'Adicionar à biblioteca do servidor' }).isEnabled(), true);
  await page.getByRole('button', { name: 'Adicionar à biblioteca do servidor' }).dispatchEvent('click');
  await page.waitForURL(/\/manga\/test\.kotlin\/mh-/);
  assert.equal(await page.getByLabel('Buscar mangá').count(), 0);
  await page.getByRole('button', { name: 'Voltar aos resultados' }).click();
  // The executed search keeps its criteria in the URL (`?query=` for a global search).
  await page.waitForURL((url) => url.pathname === '/sources/search' && url.searchParams.get('query') === 'Wire');

  try {
    await page.waitForFunction((expected) => Math.abs(window.scrollY - expected) <= 1, searchScroll, { timeout: 5000 });
  } catch (error) {
    await page.screenshot({
      path: path.join(artifacts, 'search-scroll-failure.png'),
      fullPage: true,
    });

    throw new Error(
      `Search return scroll expected ${searchScroll}; actual ${await page.evaluate(() => JSON.stringify({ scroll: window.scrollY, height: document.documentElement.scrollHeight, viewport: window.innerHeight }))}`,
      { cause: error },
    );
  }

  await page.setViewportSize({ width: 1440, height: 1000 });
  assert.equal(await page.getByLabel('Buscar mangá').inputValue(), 'Wire');
  await globalResult.click();
  await page.waitForURL(/\/manga\/test\.kotlin\/mh-/);
  await page.getByRole('button', { name: 'Voltar aos resultados' }).waitFor();
  // Migration searches only the other installed sources; with none it offers no search, and leaving
  // the dialog changes nothing.
  await page.getByRole('button', { name: 'Mais ações', exact: true }).click();
  await page.getByRole('menuitem', { name: 'Migrar fonte' }).click();
  const migration = page.getByRole('dialog', { name: 'Migrar fonte', exact: true });

  await migration.getByText('Nenhuma outra fonte compatível instalada.', { exact: true }).waitFor();
  assert.equal(await migration.getByLabel('Buscar mangá').count(), 0);
  await migration.getByRole('button', { name: 'Sair sem migrar', exact: true }).click();
  await migration.waitFor({ state: 'detached' });
  await page.getByRole('button', { name: 'Voltar aos resultados' }).waitFor();
  // Entering through the menu after opening details starts clean and drops the return context.
  await page.getByRole('navigation', { name: 'Navegação principal' }).getByRole('link', { name: 'Fontes', exact: true }).click();
  await cleanSearch();
  await page.goBack();
  await page.waitForURL(/\/manga\/test\.kotlin\/mh-/);
  await page.getByRole('button', { name: 'Voltar para Minha biblioteca' }).waitFor();
  // Browser history is a common entry: nothing is restored from memory, but a URL with criteria
  // runs its search again (a global search keeps only the text and has no source filters).
  await page.goBack();
  await page.waitForURL((url) => url.pathname === '/sources/search' && url.searchParams.get('query') === 'Wire');
  assert.equal(await page.getByLabel('Buscar mangá').inputValue(), 'Wire');
  assert.equal(await page.getByLabel('Fonte', { exact: true }).inputValue(), '');
  await page
    .getByRole('region', { name: 'Resultados de Kotlin consumer fixture' })
    .getByRole('link', { name: /Wire round trip/ })
    .waitFor();
  assert.equal(await page.getByLabel('Order', { exact: true }).count(), 0);
  await page.goForward();
  await page.waitForURL(/\/manga\/test\.kotlin\/mh-/);
  await page.reload();
  const workControls = page.locator('.work-controls');

  await workControls.getByRole('button', { name: 'Adicionar à minha biblioteca', exact: true }).click();
  const personalCategories = workControls.getByRole('combobox', { name: 'Minhas categorias', exact: true });

  await personalCategories.waitFor({ state: 'attached' });
  assert.deepEqual(
    await workControls.evaluate((group) =>
      Array.from(
        group.querySelectorAll('[role="combobox"], :scope > button'),
        (control) => control.getAttribute('aria-label') ?? control.textContent.trim(),
      ),
    ),
    ['Categorias do servidor', 'Minhas categorias', 'Classificação NSFW', 'Remover da minha biblioteca', 'Rastreadores'],
  );
  const controlSizes = await workControls
    .locator('p-multiselect, :scope > button')
    .evaluateAll((controls) => controls.map((control) => ({ width: control.offsetWidth, height: control.offsetHeight })));

  assert.equal(controlSizes.length, 4);
  assert.deepEqual(controlSizes, Array(4).fill(controlSizes[0]));
  const desktopViewport = page.viewportSize();

  await page.setViewportSize({ width: 390, height: 844 });
  const mobileWidths = await workControls
    .locator('p-multiselect, :scope > button')
    .evaluateAll((controls) => controls.map((control) => control.offsetWidth));

  assert.deepEqual(mobileWidths, Array(4).fill(await workControls.evaluate((controls) => controls.clientWidth)));
  await page.setViewportSize(desktopViewport);
  const serverCategories = page.getByRole('combobox', { name: 'Categorias do servidor', exact: true });

  await workControls.locator('p-multiselect').filter({ has: serverCategories }).click();
  await workControls.locator('input[aria-expanded="true"]').waitFor({ state: 'attached' });
  await page.getByRole('listbox').press('Escape');
  await page.getByRole('listbox').waitFor({ state: 'hidden' });
  await workControls.getByRole('button', { name: 'Remover da minha biblioteca', exact: true }).click();
  await personalCategories.waitFor({ state: 'detached' });
  const checkTrigger = page.locator('.chapter-toolbar').getByRole('button', { name: 'Verificação', exact: true });

  await checkTrigger.click();
  const workCheck = page.getByRole('dialog', { name: 'Verificação desta obra', exact: true });

  await workCheck.getByRole('button', { name: 'Verificar esta obra agora', exact: true }).waitFor();
  await page.keyboard.press('Escape');
  await workCheck.waitFor({ state: 'hidden' });
  // A reload loses the in-memory context, so the return leads to the library.
  await page.getByRole('button', { name: 'Voltar para Minha biblioteca' }).waitFor();
  await page.screenshot({
    path: path.join(artifacts, 'desktop-library-manga.png'),
    fullPage: true,
  });
  // The saved work's cover comes from its stored copy even while the source refuses covers.
  await writeFile(controlPath, '{"coverFails":true}');
  await page.reload();
  await page.getByRole('button', { name: 'Mais ações', exact: true }).waitFor();
  const detailsCover = page.locator('.details-heading img');
  const coverLoaded = () => detailsCover.evaluate((image) => image.complete && image.naturalWidth > 0);

  await page.waitForFunction(() => {
    const image = document.querySelector('.details-heading img');

    return image?.complete && image.naturalWidth > 0;
  });
  // The frontend resolves API addresses against its <base href>, so compare the path only.
  const storedCoverSrc = await detailsCover.getAttribute('src');
  const storedCoverUrl = new URL(storedCoverSrc, base);
  const storedCover = storedCoverUrl.pathname + storedCoverUrl.search;

  assert.equal(storedCoverUrl.origin, new URL(base).origin);
  assert.match(storedCover, /^\/api\/library\/entries\/mh-[0-7][0-9A-HJKMNP-TV-Z]{25}\/cover\?v=[0-9a-f]{12}$/);
  // A failed refresh keeps the previous cover and shows a recoverable error.
  // The cover action appears only while the pointer is over the cover.
  await page.locator('.cover-frame').hover();
  await page.getByRole('button', { name: 'Atualizar capa', exact: true }).click();
  await page.getByRole('alert').filter({ hasText: 'Não foi possível atualizar a capa; a capa anterior foi mantida.' }).waitFor();
  assert.equal(await detailsCover.getAttribute('src'), storedCoverSrc);
  assert.equal(await coverLoaded(), true);
  // A successful refresh replaces the image without reloading the page.
  await writeFile(controlPath, '{"coverVariant":"ui-smoke"}');
  // The cover action appears only while the pointer is over the cover.
  await page.locator('.cover-frame').hover();
  await page.getByRole('button', { name: 'Atualizar capa', exact: true }).click();
  await page.getByRole('status').filter({ hasText: 'Capa atualizada.' }).waitFor();
  assert.equal(await page.getByRole('alert').filter({ hasText: 'capa anterior' }).count(), 0);
  await page.waitForFunction((previous) => {
    const image = document.querySelector('.details-heading img');

    return image?.getAttribute('src') !== previous && image?.complete && image.naturalWidth > 0;
  }, storedCoverSrc);
  const replacedCoverUrl = new URL(await detailsCover.getAttribute('src'), base);
  const replacedCover = replacedCoverUrl.pathname + replacedCoverUrl.search;

  assert.match(replacedCover, /\?v=[0-9a-f]{12}$/);
  const savedEntry = (await (await api('/api/library')).json())[0];

  assert.equal(savedEntry.coverUrl, replacedCover);
  await writeFile(controlPath, '{}');
  await page.getByRole('link', { name: 'Downloads', exact: false }).first().click();
  assert.equal(
    await page.locator('.job-title h3 a').getAttribute('href'),
    '/manga/test.kotlin/' + (await (await api('/api/library')).json())[0].libraryId,
  );
  assert.equal(await page.locator('.job-meta a').count(), 0);
  const queued = (await (await api('/api/downloads')).json()).jobs[0];

  await page.getByRole('button', { name: 'Pausar', exact: true }).click();
  await page.getByText('Pausado', { exact: true }).waitFor();
  await page.getByRole('button', { name: 'Retomar', exact: true }).click();
  await page.getByText('Na fila', { exact: true }).waitFor();
  await page.getByRole('button', { name: 'Cancelar', exact: true }).click();
  await page.getByText('Cancelado', { exact: true }).waitFor();
  const snapshot = await (await api('/api/downloads')).json();
  const cancelled = await (await api(`/api/downloads/${queued.id}`)).json();

  assert.equal(cancelled.status, 'CANCELLED');
  assert.equal(await page.getByRole('button', { name: 'Pausar todos', exact: true }).isDisabled(), true);
  assert.equal(cancelled.saveAsCbz, false);
  assert.equal(cancelled.splitTallImages, false);
  assert.equal(JSON.stringify(cancelled).includes('private-ui'), false);
  assert.equal(JSON.stringify(snapshot).includes('private-ui'), false);
  await page.locator('.job-title h3 a').click();
  await page.getByRole('button', { name: 'Mais ações', exact: true }).click();
  await page.getByRole('menuitem', { name: 'Remover da biblioteca do servidor', exact: true }).click();
  await page
    .getByRole('alertdialog', { name: 'Remover da biblioteca do servidor' })
    .getByRole('button', { name: 'Remover da biblioteca do servidor', exact: true })
    .click();
  await page.waitForURL('**/server-library');
  await page.getByRole('heading', { name: 'A biblioteca está vazia' }).waitFor();
  await page.goto(`${base}/manga/test.kotlin/9007199254740993`);
  await page.getByRole('alert').filter({ hasText: 'Este mangá não está na sua biblioteca.' }).waitFor();
  await page.getByRole('link', { name: 'Downloads', exact: false }).first().click();
  await page.locator('.job-content').first().waitFor({ state: 'hidden' });
  assert.equal((await api(`/api/downloads/${cancelled.id}`)).status, 404);
  assert.equal(await page.locator('.job-meta a').count(), 0);
  // Controlled presentation states complement the real HTTP flow above; no source download is claimed.
  const view = {
    ...snapshot,
    cursor: snapshot.cursor + 1000,
    jobs: [
      {
        ...cancelled,
        status: 'PROCESSING',
        completedPages: 2,
        sourcePageCount: 2,
        outputFileCount: 0,
        warning: null,
        errorCode: null,
      },
    ],
  };

  const presentationContext = await browser.newContext({
    storageState: await page.context().storageState(),
    viewport: desktopViewport,
    locale: 'pt-BR',
  });
  const presentation = await presentationContext.newPage();

  const liveView = () => ({
    ...view,
    jobs: view.jobs.filter((job) => job.status !== 'COMPLETED_WITH_WARNING'),
  });

  await presentation.route('**/api/downloads', (route) => route.fulfill({ json: liveView() }));
  const historyRoute = (url) => url.pathname === '/api/downloads/history';

  await presentation.route(historyRoute, (route) => {
    const unfinished = liveView().jobs.length;
    const completed = 1 - unfinished;
    const waiting = Number(view.jobs[0].status === 'WAITING_FOR_HUMAN');

    return route.fulfill({ json: { jobs: view.jobs, page: 1, size: 20, total: 1, unfinished, completed, waiting, finished: completed } });
  });
  await presentation.route('**/api/events', (route) =>
    route.fulfill({
      contentType: 'text/event-stream',
      body: `event: snapshot\nid: ${view.cursor}\ndata: ${JSON.stringify(liveView())}\n\n`,
    }),
  );
  await presentation.goto(`${base}/downloads`);
  await presentation.getByText('Preparando arquivos', { exact: true }).waitFor();
  const bulkCommands = [];

  await presentation.route('**/api/downloads/actions', (route) => {
    const { action } = route.request().postDataJSON();

    bulkCommands.push(action);
    view.jobs[0] = { ...view.jobs[0], status: action === 'pause' ? 'PAUSED' : 'PROCESSING' };
    view.cursor++;

    return route.fulfill({ json: { changed: 2 } });
  });
  await presentation.getByRole('button', { name: 'Pausar todos', exact: true }).click();
  await presentation.getByRole('button', { name: 'Retomar todos', exact: true }).click();
  await presentation.getByRole('combobox', { name: 'Origem' }).selectOption('AUTOMATIC');
  await presentation.getByRole('button', { name: 'Interromper todos', exact: true }).click();
  await Promise.all([
    presentation.waitForResponse((response) => response.url().endsWith('/api/downloads/actions')),
    presentation
      .getByRole('alertdialog', { name: 'Interromper todos' })
      .getByRole('button', { name: 'Interromper todos', exact: true })
      .click(),
  ]);
  await presentation.getByRole('combobox', { name: 'Origem' }).selectOption('ALL');
  assert.deepEqual(bulkCommands, ['pause', 'resume', 'cancel']);
  await presentation.getByText('Etapa 2 de 2 · Preparação dos arquivos', { exact: true }).waitFor();
  assert.equal(await presentation.locator('.job-content progress').count(), 0);
  assert.equal(await presentation.locator('.processing-spinner').count(), 1);
  await presentation.screenshot({ path: path.join(artifacts, 'desktop-processing.png'), fullPage: true });
  view.cursor++;
  view.jobs[0] = {
    ...view.jobs[0],
    status: 'COMPLETED_WITH_WARNING',
    outputFileCount: 4,
    warning: 'page 1: IMAGE_PROCESSING_FALLBACK',
  };
  await presentation.reload();
  await presentation.getByText('Concluído com aviso', { exact: true }).waitFor();
  await presentation.getByText('Algumas imagens foram mantidas inteiras.', { exact: false }).waitFor();
  await presentation.getByText('4 arquivos na saída', { exact: true }).waitFor();
  await presentation.screenshot({ path: path.join(artifacts, 'desktop-warning.png'), fullPage: true });
  await presentation.setViewportSize({ width: 390, height: 844 });
  assert.equal(await presentation.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth), true);
  await presentation.screenshot({ path: path.join(artifacts, 'mobile-warning.png'), fullPage: true });
  view.cursor++;
  view.jobs[0] = {
    ...view.jobs[0],
    status: 'WAITING_FOR_HUMAN',
    warning: null,
    interventionId: 'controlled-intervention',
  };
  view.interventions = [
    {
      id: 'controlled-intervention',
      sessionId: 'test-session',
      sourceId: 'test.kotlin',
      state: 'WAITING_FOR_HUMAN',
      reason: 'READER_VERIFICATION_REQUIRED',
      browserAvailable: true,
      revision: 1,
      updatedAt: Date.now(),
    },
  ];
  await presentation.goto(`${base}/downloads`);
  await presentation.getByText('Aguardando você', { exact: true }).waitFor();
  await presentation.getByRole('link', { name: /^Abrir verificação/ }).click();
  await presentation.getByRole('button', { name: 'Abrir verificação', exact: true }).waitFor();
  view.cursor++;
  view.interventions[0].state = 'EXPIRED';
  await presentation.reload();
  await presentation.getByText('Essa verificação terminou.', { exact: false }).waitFor();
  assert.equal(await presentation.getByRole('button', { name: 'Abrir verificação', exact: true }).count(), 0);
  await presentationContext.close();
  // Preference persistence and translation use the real application API/SQLite.
  await page.setViewportSize({ width: 1440, height: 1000 });
  await page.goto(`${base}/settings`);
  assert.equal(await page.getByLabel('Idioma da interface').count(), 0);
  await page.goto(`${base}/account`);
  await page.getByRole('heading', { name: 'Minha conta', exact: true }).waitFor();
  assert.equal(await page.getByLabel('Idioma da interface').count(), 0);
  await page.goto(`${base}/preferences`);
  // The interface language stays a draft until "Salvar".
  const preferenceWrites = [];
  const capturePreferenceWrite = (request) => {
    const pathname = new URL(request.url()).pathname;

    if (['PUT', 'PATCH', 'POST', 'DELETE'].includes(request.method()) && pathname.startsWith('/api/me/')) {
      preferenceWrites.push(pathname);
    }
  };

  page.on('request', capturePreferenceWrite);
  await page.getByLabel('Idioma da interface').selectOption('en-us');
  assert.equal(await page.locator('#hide-nsfw-default').count(), 0);
  assert.notEqual(await page.locator('html').getAttribute('lang'), 'en-US');
  assert.deepEqual(preferenceWrites, []);
  await page.getByRole('button', { name: 'Salvar', exact: true }).click();
  await page.getByText('Preferences saved.', { exact: true }).waitFor();
  assert.deepEqual(preferenceWrites, ['/api/me/preferences/pages/interface']);
  page.off('request', capturePreferenceWrite);
  assert.equal(await page.locator('html').getAttribute('lang'), 'en-US');
  await page.reload();
  await page.getByRole('heading', { name: 'Preferences', exact: true }).waitFor();
  assert.equal(await page.getByLabel('Interface language').inputValue(), 'en-us');
  // The same save bar as the server settings: full width and at least 44 px tall on a phone.
  await page.setViewportSize({ width: 390, height: 800 });
  const preferencesSave = await page.locator('[data-save-bar]').boundingBox();
  const preferencesContent = await page.locator('.settings-content').boundingBox();

  assert.ok(preferencesSave && preferencesContent && preferencesSave.height >= 44);
  assert.ok(Math.abs(preferencesSave.width - preferencesContent.width) < 2);
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth));
  await page.setViewportSize({ width: 1440, height: 1000 });
  const other = await browser.newContext({ locale: 'pt-BR' });
  const otherPage = await other.newPage();

  await otherPage.goto(`${base}/preferences`);
  // Before sign-in only the browser decides the language.
  await signIn(otherPage, 'admin', '123456');
  await otherPage.getByRole('heading', { name: 'Preferences', exact: true }).waitFor();
  assert.equal(await otherPage.getByLabel('Interface language').inputValue(), 'en-us');
  await other.close();
  await page.goto(`${base}/settings?page=catalog`);
  await page.getByRole('heading', { name: 'Server settings', exact: true }).waitFor();

  // Restart the owned server against the same disposable database.
  assert.equal(await page.getByLabel('Search validity (minutes)').inputValue(), '10');
  assert.equal(await page.getByLabel('Details and chapters validity (minutes)').inputValue(), '45');
  await api(`/api/catalog/test.kotlin/search`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: '{}',
  });
  await api(`/api/catalog/test.kotlin/9007199254740993/details`, { method: 'POST' });
  assert.equal((await api(`/api/library/test.kotlin/9007199254740993`, { method: 'PUT' })).status, 200);
  const storageAdmission = await api('/api/downloads', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ sourceId: cancelled.sourceId, mangaId: cancelled.mangaId, chapterIds: [cancelled.chapterId] }),
  });

  assert.equal(storageAdmission.status, 200);
  // The restart completes the controlled download with an application-shaped output folder.
  const downloads = await realpath(path.join(owned, 'downloads'));
  const [{ id: completedJob }] = await storageAdmission.json();
  const outputFolder = path.join(downloads, 'library', 'manga-Controlled-0123abcd', `chapter-Chapter-${completedJob}`);

  await mkdir(outputFolder, { recursive: true });
  await writeFile(path.join(outputFolder, '000000__000000.png'), Buffer.alloc(3000, 1));
  await writeFile(path.join(outputFolder, 'manifest.json'), JSON.stringify({ version: 1, downloadId: completedJob }));
  const readerJob = 'ui-reader-cbz';
  const readerImage = await readFile(path.join(project, 'packages/extractor-runner/test/fixtures/tall.png'));
  const readerFiles = [0, 1, 2].map((page) => [`00000${page}__000000.png`, readerImage]);
  const readerCbz = path.join(downloads, 'library', 'manga-Gone-12345678', `chapter-Gone-chapter-${readerJob}.cbz`);

  await mkdir(path.dirname(readerCbz), { recursive: true });
  await writeFile(
    readerCbz,
    storedZip([
      ...readerFiles,
      [
        'manifest.json',
        Buffer.from(
          JSON.stringify({
            version: 1,
            downloadId: readerJob,
            sourcePageCount: 3,
            outputFileCount: 3,
            options: { saveAsCbz: true, splitTallImages: true, splitTargetHeightPx: 4096 },
            sourceChecksums: [],
            files: readerFiles.map(([name, data], page) => ({ page, part: 0, name, bytes: data.length, checksum: sha256(data) })),
            warnings: [],
          }),
        ),
      ],
    ]),
  );
  const server = backend.child;

  server.kill();
  await Promise.race([new Promise((resolve) => server.once('exit', resolve)), delay(5000)]);
  assert.ok(server.exitCode !== null || server.signalCode !== null, 'owned server must stop before restart');
  backend = launchBackend(project, owned, port, [
    ...serverArguments.map((argument) =>
      argument.startsWith('--manga.sqlite.migration-locations=')
        ? `${argument},filesystem:${path.join(project, 'backend/server/src/test/resources/db/ui-smoke-storage').replaceAll('\\', '/')}` +
          `,filesystem:${path.join(project, 'backend/server/src/test/resources/db/ui-smoke-reader').replaceAll('\\', '/')}`
        : argument,
    ),
    `--manga.sqlite.migration-placeholders.uiOutputPath=${path.relative(downloads, outputFolder).split(path.sep).join('/')}`,
    `--manga.sqlite.migration-placeholders.uiJobId=${completedJob}`,
    `--manga.sqlite.migration-placeholders.uiReaderCbz=${path.relative(downloads, readerCbz).split(path.sep).join('/')}`,
    `--manga.sqlite.migration-placeholders.uiReaderBytes=${3 * readerImage.length}`,
    `--manga.sqlite.migration-placeholders.uiReaderJob=${readerJob}`,
  ]);
  children.push(backend.child);
  await backend.waitUntilReady();
  await page.goto(`${base}/preferences`);
  await page.getByRole('heading', { name: 'Preferences', exact: true }).waitFor();
  assert.equal(await page.getByLabel('Interface language').inputValue(), 'en-us');
  await page.goto(`${base}/settings?page=catalog`);
  await page.getByRole('heading', { name: 'Server settings', exact: true }).waitFor();

  assert.equal(await page.getByLabel('Search validity (minutes)').inputValue(), '10');
  assert.equal(await page.getByLabel('Details and chapters validity (minutes)').inputValue(), '45');
  await page.goto(`${base}/manga/test.kotlin/9007199254740993`);

  try {
    await page.getByRole('button', { name: 'More actions', exact: true }).waitFor();
  } catch (error) {
    await page.screenshot({
      path: path.join(artifacts, 'restart-library-failure.png'),
      fullPage: true,
    });
    const saved = await api(`/api/library/test.kotlin/9007199254740993`);

    throw new Error(`Restart library status ${saved.status}: ${await page.locator('main').innerText()}`, { cause: error });
  }

  await page.setViewportSize({ width: 390, height: 844 });
  await page.screenshot({
    path: path.join(artifacts, 'en-us-mobile-library-manga.png'),
    fullPage: true,
  });
  assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth), true);
  await page.setViewportSize({ width: 1440, height: 1000 });

  // Reader: a curator reads a downloaded CBZ whose source is not installed, without contacting it.
  {
    const created = await api('/api/users', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username: 'curador-cbz', password: 'senha-curador-cbz', role: 'curator' }),
    });
    const curatorId = (await created.json()).id;
    const cbzContext = await browser.newContext({ locale: 'pt-BR', viewport: { width: 1280, height: 900 } });
    const cbzPage = await cbzContext.newPage();
    const cbzRequests = [];
    const cbzErrors = [];

    cbzPage.on('request', (request) => cbzRequests.push(new URL(request.url()).pathname));
    cbzPage.on('pageerror', (error) => cbzErrors.push(error.message));
    await cbzPage.goto(`${base}/read/test.gone/gone-work/gone-1`);
    await signIn(cbzPage, 'curador-cbz', 'senha-curador-cbz');
    await cbzPage.waitForURL((url) => url.pathname === '/read/test.gone/gone-work/gone-1');
    await cbzPage.waitForFunction(() => {
      const image = document.querySelector('app-vertical-viewer figure[data-index="0"] img');

      return image instanceof HTMLImageElement && image.complete && image.naturalWidth === 20 && image.naturalHeight === 120;
    });
    assert.equal(await cbzPage.getByRole('img', { name: 'Imagem 1 de 3', exact: true }).count(), 1);
    // Only the images: no application navigation and the controls hidden.
    assert.equal(await cbzPage.getByRole('navigation', { name: 'Navegação principal' }).count(), 0);
    assert.equal(await cbzPage.locator('app-reader-controls .bar.shown').count(), 0);
    await cbzPage.mouse.move(640, 4);
    await cbzPage.getByRole('button', { name: 'Preferências do leitor', exact: true }).click();
    const cbzPreferences = cbzPage.getByRole('dialog', { name: 'Preferências do leitor' });

    assert.equal(await cbzPreferences.getByRole('radio', { name: 'Automático' }).isChecked(), true);
    await cbzPreferences.getByRole('radio', { name: 'Paginado' }).check();
    await cbzPreferences.getByText('Personalizado para esta obra.', { exact: true }).waitFor();
    await cbzPreferences.getByRole('button', { name: 'Concluir', exact: true }).click();
    await cbzPage.locator('app-paged-viewer .stage img').waitFor();
    await cbzPage.keyboard.press('ArrowLeft');
    await cbzPage.getByRole('img', { name: 'Imagem 2 de 3', exact: true }).waitFor();
    await cbzPage.waitForURL((url) => url.searchParams.get('image') === '2');
    const opened = await (
      await cbzContext.request.get(`${base}/api/reader/chapters?sourceId=test.gone&mangaId=gone-work&chapterId=gone-1`)
    ).json();

    assert.equal(opened.origin, 'downloaded');
    assert.deepEqual(
      opened.images.map((image) => [image.sourcePage, image.part, image.width, image.height]),
      [
        [0, 1, 20, 120],
        [1, 1, 20, 120],
        [2, 1, 20, 120],
      ],
    );
    assert.equal(JSON.stringify(opened).includes(readerJob), false);
    assert.equal(
      cbzRequests.some((request) => request.startsWith('/api/catalog') || request.startsWith('/api/sources/test.gone')),
      false,
    );
    await cbzPage.screenshot({ path: path.join(artifacts, 'reader-downloaded-cbz.png') });
    assert.deepEqual(cbzErrors, []);
    await cbzContext.close();
    assert.equal((await api(`/api/users/${curatorId}`, { method: 'DELETE' })).status, 204);
    // The same reader in English, opened at its last image by address.
    const pagedPreferences = await page.request.put(`${base}/api/me/reader-preferences/works?sourceId=test.gone&mangaId=gone-work`, {
      data: { mode: 'paged', direction: 'rtl', doublePage: false, doublePageStart: 1, fit: 'width' },
    });

    assert.equal(pagedPreferences.status(), 200);
    await page.goto(`${base}/read/test.gone/gone-work/gone-1?image=3`);
    await page.getByRole('img', { name: 'Image 3 of 3', exact: true }).waitFor();
    assert.equal(await page.getByRole('button', { name: 'Reader preferences', exact: true }).count(), 1);
    await page.keyboard.press('ArrowLeft');
    await page.getByRole('heading', { name: 'There is no next chapter', exact: true }).waitFor();
    await page.getByRole('button', { name: 'Back to the work', exact: true }).first().waitFor();
    // The stored comments link of the chapter just read comes last and opens in a new tab.
    const comments = page.getByRole('link', { name: 'Open comments', exact: true });

    assert.equal(await comments.getAttribute('href'), 'https://fixture.invalid/comments/gone-1');
    assert.equal(await comments.getAttribute('target'), '_blank');
    assert.equal(await comments.getAttribute('rel'), 'noopener noreferrer');
    assert.deepEqual(
      await page.locator('app-chapter-transition .mt-6 > *').evaluateAll((items) => items.map((item) => item.textContent?.trim())),
      ['Back to the work', 'Stay in this chapter', 'Open comments'],
    );
    await page
      .context()
      .route('https://fixture.invalid/comments/**', (route) =>
        route.fulfill({ status: 200, contentType: 'text/html', body: '<title>comments</title>' }),
      );
    const [discussion] = await Promise.all([page.waitForEvent('popup'), comments.click()]);

    await discussion.waitForLoadState();
    assert.equal(discussion.url(), 'https://fixture.invalid/comments/gone-1');
    await discussion.close();
    await page.context().unroute('https://fixture.invalid/comments/**');
    assert.equal(new URL(page.url()).pathname, '/read/test.gone/gone-work/gone-1');
    await page.getByRole('heading', { name: 'There is no next chapter', exact: true }).waitFor();
    await page.screenshot({ path: path.join(artifacts, 'reader-comments-link.png') });
    // Going back closes the transition.
    await page.keyboard.press('ArrowRight');
    await page.getByRole('img', { name: 'Image 3 of 3', exact: true }).waitFor();
    // Page controls sit beside the counter; the chapter controls at the ends have no neighbour here.
    await page.goto(`${base}/read/test.gone/gone-work/gone-1?image=1`);
    await page.getByRole('img', { name: 'Image 1 of 3', exact: true }).waitFor();
    await page.mouse.move(640, (page.viewportSize()?.height ?? 720) - 4);
    const control = (name) => page.locator('app-reader-controls').getByRole('button', { name, exact: true });

    await control('Next page').waitFor();
    assert.equal(await control('Previous page').isDisabled(), true);
    assert.equal(await control('Previous chapter').isDisabled(), true);
    assert.equal(await control('Next chapter').isDisabled(), true);
    await control('Next page').click();
    await page.getByRole('img', { name: 'Image 2 of 3', exact: true }).waitFor();
    await control('Previous page').click();
    await page.getByRole('img', { name: 'Image 1 of 3', exact: true }).waitFor();
    assert.equal(await page.getByRole('heading', { name: 'There is no previous chapter', exact: true }).count(), 0);
    await control('Next page').click();
    await control('Next page').click();
    await page.getByRole('img', { name: 'Image 3 of 3', exact: true }).waitFor();
    await control('Next page').click();
    await page.getByRole('heading', { name: 'There is no next chapter', exact: true }).waitFor();
    await control('Previous page').click();
    await page.getByRole('heading', { name: 'There is no next chapter', exact: true }).waitFor({ state: 'hidden' });
    // Keyboard focus is visible and the navigation group stays on one line on a phone.
    await page.goto(`${base}/read/test.gone/gone-work/gone-1?image=2`);
    await page.getByRole('img', { name: 'Image 2 of 3', exact: true }).waitFor();
    await page.mouse.move(640, (page.viewportSize()?.height ?? 720) - 4);
    const pageControls = page.locator('app-reader-controls .navigation').getByRole('button', { name: /^(Previous|Next) page$/ });

    await pageControls.first().focus();
    await page.keyboard.press('Tab');
    assert.equal(await pageControls.last().evaluate((button) => button.matches(':focus-visible')), true);
    await page.setViewportSize({ width: 375, height: 812 });
    await page.mouse.move(187, 808);
    const rows = await page
      .locator('app-reader-controls .navigation > *')
      .evaluateAll((items) => [
        ...new Set(items.map((item) => Math.round(item.getBoundingClientRect().top + item.getBoundingClientRect().height / 2))),
      ]);

    assert.equal(rows.length, 1, 'the navigation group does not wrap');
    await page.screenshot({ path: path.join(artifacts, 'reader-controls-mobile.png') });
    await page.setViewportSize({ width: 1440, height: 1000 });
    await page.goto(`${base}/server-library`);
  }

  // Storage: real usage, a dismissed confirmation, covers captured again and chapters kept in history.
  const storageUsage = async () => (await api(`/api/storage`)).json();
  const before = await storageUsage();

  assert.ok(before.coversBytes > 0, 'the saved work has a stored cover');
  assert.ok(before.chaptersBytes >= 3000, 'the completed download output is measured');
  await page.goto(`${base}/settings?page=maintenance`);
  await page.waitForURL((url) => url.searchParams.get('page') === 'maintenance');
  await page.getByRole('heading', { name: 'Storage', exact: true }).waitFor();
  const figure = (kind) => page.locator(`[data-storage="${kind}"]`);

  await figure('total').waitFor();
  await figure('thumbnails').waitFor();
  assert.notEqual((await figure('covers').innerText()).trim(), '0 B');
  assert.notEqual((await figure('chapters').innerText()).trim(), '0 B');
  await page.getByRole('button', { name: 'Delete all covers', exact: true }).click();
  const coverDialog = page.getByRole('alertdialog', { name: 'Delete all covers?' });

  await coverDialog.waitFor();
  await page.screenshot({ path: path.join(artifacts, 'storage-confirmation.png'), fullPage: true });
  await coverDialog.getByRole('button', { name: 'Keep', exact: true }).click();
  await coverDialog.waitFor({ state: 'hidden' });
  assert.deepEqual(await storageUsage(), before);
  await page.getByRole('button', { name: 'Delete all covers', exact: true }).click();
  const [coverResponse] = await Promise.all([
    page.waitForResponse((response) => response.url() === `${base}/api/storage/covers/delete`),
    coverDialog.getByRole('button', { name: 'Delete covers', exact: true }).click(),
  ]);

  assert.equal(coverResponse.ok(), true, await coverResponse.text());
  await page
    .getByRole('status')
    .filter({ hasText: /Covers deleted\. .+ freed\./ })
    .waitFor();
  await page.waitForFunction(() => document.querySelector('[data-storage="covers"]')?.textContent?.trim() === '0 B');
  assert.equal((await storageUsage()).coversBytes, 0);
  // Chapter thumbnails have their own line and deletion, which leaves covers and downloads alone.
  const beforeThumbnails = await storageUsage();

  await page.getByRole('button', { name: 'Delete all thumbnails', exact: true }).click();
  const thumbnailDialog = page.getByRole('alertdialog', { name: 'Delete all thumbnails?' });

  await thumbnailDialog.waitFor();
  const [thumbnailResponse] = await Promise.all([
    page.waitForResponse((response) => response.url() === `${base}/api/storage/thumbnails/delete`),
    thumbnailDialog.getByRole('button', { name: 'Delete thumbnails', exact: true }).click(),
  ]);

  assert.equal(thumbnailResponse.ok(), true, await thumbnailResponse.text());
  await page
    .getByRole('status')
    .filter({ hasText: /Thumbnails deleted\. .+ freed\./ })
    .waitFor();
  await page.waitForFunction(() => document.querySelector('[data-storage="thumbnails"]')?.textContent?.trim() === '0 B');
  assert.equal((await storageUsage()).thumbnailsBytes, 0);
  assert.equal((await storageUsage()).chaptersBytes, beforeThumbnails.chaptersBytes);
  const uncached = (await (await api(`/api/library`)).json())[0];

  assert.equal(uncached.coverUrl, `/api/library/entries/${uncached.libraryId}/cover`);
  await page.goto(`${base}/server-library`);
  await page.waitForFunction(() => [...document.querySelectorAll('main img')].some((image) => image.complete && image.naturalWidth > 0));
  assert.match((await (await api(`/api/library`)).json())[0].coverUrl, /\/cover\?v=[0-9a-f]{12}$/);
  assert.equal((await storageUsage()).coversBytes, before.coversBytes);
  const librarySearch = page.getByRole('searchbox', { name: 'Search the library' });
  const savedWork = page.getByRole('heading', { name: uncached.title, exact: true });

  assert.equal(await page.getByRole('link', { name: 'Search manga', exact: true }).count(), 0);
  await librarySearch.fill(`  ${uncached.title.toUpperCase()}  `);
  await savedWork.waitFor();
  await librarySearch.fill('no matching work 123456789');
  await page.getByRole('heading', { name: 'No works match your filters.' }).waitFor();
  await savedWork.waitFor({ state: 'hidden' });
  await page.getByRole('button', { name: 'Clear search', exact: true }).click();
  await savedWork.waitFor();
  assert.equal(await librarySearch.inputValue(), '');
  assert.equal(await librarySearch.evaluate((input) => input === document.activeElement), true);
  await librarySearch.fill('no matching work 123456789');
  await page.getByRole('button', { name: 'Clear filter' }).click();
  await savedWork.waitFor();
  assert.equal(await librarySearch.inputValue(), '');
  await page.goto(`${base}/settings?page=maintenance`);
  await page.getByRole('button', { name: 'Delete all downloaded chapters', exact: true }).click();
  const chapterDialog = page.getByRole('alertdialog', { name: 'Delete all downloaded chapters?' });

  await chapterDialog.getByRole('button', { name: 'Delete chapters', exact: true }).click();
  await page
    .getByRole('status')
    .filter({ hasText: /Downloaded chapters deleted\. .+ freed\./ })
    .waitFor();
  await page.waitForFunction(() => document.querySelector('[data-storage="chapters"]')?.textContent?.trim() === '0 B');
  await page.screenshot({ path: path.join(artifacts, 'storage-deleted.png'), fullPage: true });
  assert.equal((await storageUsage()).chaptersBytes, 0);
  assert.equal(existsSync(outputFolder), false);
  const history = await (await api(`/api/downloads/${completedJob}`)).json();

  assert.equal(history.status, 'COMPLETED');
  assert.equal(history.outputRemoved, true);
  assert.equal(history.outputPath, null);
  // A fresh session sees the same history after deleting the files.
  const real = await browser.newContext({ locale: 'en-US' });
  const realPage = await real.newPage();

  await realPage.goto(`${base}/downloads`);
  await signIn(realPage, 'admin', '123456', true);
  await realPage.getByText('Files removed', { exact: true }).first().waitFor();
  assert.equal(await realPage.getByText(/^Saved to /).count(), 0);
  await realPage.screenshot({
    path: path.join(artifacts, 'downloads-files-removed.png'),
    fullPage: true,
  });
  await real.close();

  for (const [locale, routes] of [
    [
      'en-us',
      [
        ['server-library', 'Server Library'],
        ['sources', 'Sources'],
        ['downloads', 'Downloads'],
        ['interventions', 'Verifications'],
        ['interventions/missing/browser', 'Browser verification'],
        ['settings', 'Server settings'],
        ['account', 'My account'],
        ['preferences', 'Preferences'],
        ['users', 'Users'],
      ],
    ],
    [
      'pt-br',
      [
        ['server-library', 'Biblioteca do servidor'],
        ['sources', 'Fontes'],
        ['downloads', 'Downloads'],
        ['interventions', 'Verificações'],
        ['interventions/missing/browser', 'Verificação no navegador'],
        ['settings', 'Configurações do servidor'],
        ['account', 'Minha conta'],
        ['preferences', 'Preferências'],
        ['users', 'Usuários'],
      ],
    ],
  ]) {
    await page.goto(`${base}/preferences`);
    await page.locator('#interface-language').selectOption(locale);
    await page.locator('[data-save-bar]').click();
    await page.waitForFunction((expected) => document.documentElement.lang.toLowerCase() === expected, locale);

    for (const [route, heading] of routes) {
      await page.goto(`${base}/${route}`);
      await page
        .getByRole('heading', { name: heading, exact: route !== 'downloads' })
        .first()
        .waitFor();
      assert.equal(
        await page
          .getByRole('navigation', {
            name: locale === 'en-us' ? 'Main navigation' : 'Navegação principal',
            exact: true,
          })
          .getAttribute('aria-label'),
        locale === 'en-us' ? 'Main navigation' : 'Navegação principal',
      );
      await page.screenshot({
        path: path.join(artifacts, `${locale}-${route.replaceAll('/', '-')}.png`),
        fullPage: true,
      });

      if (route === 'settings') {
        const english = locale === 'en-us';

        const title = english ? 'Download while reading' : 'Baixar enquanto lê';
        const readahead = page.getByRole('region', { name: title, exact: true });

        await readahead.waitFor();
        const amount = readahead.getByLabel(english ? 'Download ahead' : 'Baixar à frente', { exact: true });
        const options = readahead.getByRole('option');

        assert.deepEqual(
          await options.allTextContents(),
          english
            ? ['Disabled', 'Next chapter', 'Next 2 chapters', 'Next 5 chapters', 'Next 10 chapters']
            : ['Desativado', 'Próximo capítulo', 'Próximos 2 capítulos', 'Próximos 5 capítulos', 'Próximos 10 capítulos'],
        );
        const skipRead = readahead.getByRole('checkbox');
        const online = readahead.getByRole('radio', {
          name: english ? 'Downloaded chapters and online reading' : 'Capítulos baixados e leitura online',
        });

        assert.ok(await skipRead.isChecked());
        assert.ok(!(await online.isChecked()));
        assert.ok((await online.boundingBox()).width <= 24);
        await amount.selectOption({ index: 0 });
        assert.ok(await skipRead.isDisabled());
        assert.ok(await online.isDisabled());
        await amount.selectOption({ index: 3 });
        assert.ok(await skipRead.isEnabled());
        assert.ok(await online.isEnabled());
        const save = page.getByRole('button', { name: english ? 'Save' : 'Salvar', exact: true });

        await save.click();
        const saved = page.getByText(english ? 'Settings saved.' : 'Configurações salvas.', { exact: true });

        await saved.waitFor();
        assert.equal((await (await api('/api/automation/readahead')).json()).count, 5);
        await amount.selectOption({ index: 2 });
        // The previous success notice is still visible, so wait for this save's own answer.
        const resaved = page.waitForResponse(
          (response) => response.request().method() === 'PUT' && new URL(response.url()).pathname === '/api/settings/pages/downloads',
        );

        await save.click();
        assert.equal((await resaved).status(), 200);
        await saved.waitFor();
        assert.equal((await (await api('/api/automation/readahead')).json()).count, 2);
        await readahead.screenshot({ path: path.join(artifacts, `${locale}-readahead.png`) });
      }

      if (route === 'server-library') {
        await page.route('**/api/library?**', (route) =>
          route.fulfill({
            status: 503,
            contentType: 'application/json',
            body: '{"code":"RUNTIME_UNAVAILABLE"}',
          }),
        );
        await page.reload();
        await page.getByRole('alert').waitFor();
        assert.equal(
          await page
            .getByRole('heading', {
              name: locale === 'en-us' ? 'The library is empty' : 'A biblioteca está vazia',
            })
            .count(),
          0,
        );
        await page.unroute('**/api/library?**');
        await page
          .getByRole('button', {
            name: locale === 'en-us' ? 'Try again' : 'Tentar novamente',
            exact: true,
          })
          .click();
        await page.getByRole('heading', { name: 'Wire round trip', exact: true }).waitFor();
        await page.setViewportSize({ width: 390, height: 844 });
        await page.screenshot({
          path: path.join(artifacts, `${locale}-mobile-library.png`),
          fullPage: true,
        });
        await page.goto(`${base}/manga/test.kotlin/9007199254740993`);
        await page
          .getByRole('button', {
            name: locale === 'en-us' ? 'More actions' : 'Mais ações',
            exact: true,
          })
          .waitFor();
        await page.screenshot({
          path: path.join(artifacts, `${locale}-mobile-manga.png`),
          fullPage: true,
        });
        assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth), true);
        const resumeFailedChapters = await pauseRequest('**/api/library/entries/*/details', {
          status: 502,
          contentType: 'application/json',
          body: '{"code":"RUNTIME_UNAVAILABLE"}',
        });

        await page
          .getByRole('button', {
            name: locale === 'en-us' ? 'Refresh chapter list' : 'Atualizar lista de capítulos',
          })
          .click();
        await page
          .getByRole('status', {
            name: locale === 'en-us' ? 'Refreshing chapter list…' : 'Atualizando lista de capítulos…',
          })
          .waitFor();
        await page.screenshot({
          path: path.join(artifacts, `${locale}-mobile-skeleton-chapters.png`),
          fullPage: true,
        });
        await resumeFailedChapters();
        await page.getByRole('alert').waitFor();
        assert.equal(await page.locator('.catalog-skeleton').count(), 0);
        assert.equal(await page.locator('.chapter-row').count(), 1);
        await page.getByRole('heading', { name: 'Wire round trip', exact: true }).waitFor();
        await page.unroute('**/api/library/entries/*/details');
        await page.goto(`${base}/manga/test.kotlin/missing`);
        await page
          .getByRole('alert')
          .filter({
            hasText: locale === 'en-us' ? 'This manga is not in your library.' : 'Este mangá não está na sua biblioteca.',
          })
          .waitFor();
        await page.setViewportSize({ width: 1440, height: 1000 });
      }

      if (route === 'settings') {
        await page.goto(`${base}/settings?page=catalog`);
        const input = page.locator('#search-ttl');
        const save = page.getByRole('button', {
          name: locale === 'en-us' ? 'Save' : 'Salvar',
          exact: true,
        });

        await input.fill('0');
        await save.click();
        await page
          .getByRole('alert')
          .filter({
            hasText: locale === 'en-us' ? 'Enter positive whole minutes' : 'Informe minutos inteiros positivos',
          })
          .waitFor();
        assert.equal((await (await api(`/api/settings/catalog-cache`)).json()).searchTtlMinutes, 10);
        await input.fill('11');
        await page.route('**/api/settings/pages/catalog', (route) =>
          route.request().method() === 'PUT'
            ? route.fulfill({
                status: 503,
                contentType: 'application/json',
                body: '{"code":"RUNTIME_UNAVAILABLE"}',
              })
            : route.continue(),
        );
        await save.click();
        await page
          .getByRole('alert')
          .filter({
            hasText: locale === 'en-us' ? 'Sources are currently unavailable.' : 'As fontes estão indisponíveis no momento.',
          })
          .waitFor();
        assert.equal(
          await page
            .getByText(locale === 'en-us' ? 'Settings saved.' : 'Configurações salvas.', {
              exact: true,
            })
            .count(),
          0,
        );
        assert.equal(await input.inputValue(), '11');
        await page.unroute('**/api/settings/pages/catalog');
      }
    }
  }

  // A failed save preserves both the persisted preference and the current presentation.
  await page.goto(`${base}/preferences`);
  await page.getByRole('heading', { name: 'Preferências', exact: true }).waitFor();
  await page.route('**/api/me/preferences/pages/interface', (route) =>
    route.fulfill({
      status: 503,
      contentType: 'application/json',
      body: '{"code":"UNAVAILABLE"}',
    }),
  );
  await page.locator('#interface-language').selectOption('en-us');
  await page.getByRole('button', { name: 'Salvar', exact: true }).click();
  await page.locator('app-save-bar [role="alert"]').waitFor();
  // The draft stays for review while the server and the interface keep the saved language.
  assert.equal(await page.locator('#interface-language').inputValue(), 'en-us');
  assert.equal(await page.locator('html').getAttribute('lang'), 'pt-BR');
  assert.equal((await (await api(`/api/me/language`)).json()).language, 'pt-br');
  await page.unroute('**/api/me/preferences/pages/interface');

  // Failed startup read uses temporary browser selection; retry restores server selection.
  await page.route('**/api/me/language', (route) => route.fulfill({ status: 503 }));
  await page.reload();
  await page.getByRole('alert').filter({ hasText: 'Não foi possível carregar o idioma salvo.' }).waitFor();
  await page.screenshot({ path: path.join(artifacts, 'desktop-language-error.png') });
  await api(`/api/me/language`, {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: '{"language":"en-us"}',
  });
  await page.unroute('**/api/me/language');
  // The read is also repeated when the event connection opens, so the warning may already be gone.
  const languageRetry = page.getByRole('alert').getByRole('button', { name: 'Tentar novamente', exact: true });

  if (await languageRetry.isVisible()) {
    assert.match((await languageRetry.getAttribute('class')) ?? '', /text-button/);
    await languageRetry.click();
  }

  await page.getByRole('heading', { name: 'Preferences', exact: true }).waitFor();
  assert.equal(await page.getByRole('alert').count(), 0);
  await page.getByLabel('Interface language').selectOption('auto');
  await page.getByRole('button', { name: 'Save', exact: true }).click();
  await page.getByRole('heading', { name: 'Preferências', exact: true }).waitFor();
  assert.equal((await (await api(`/api/me/language`)).json()).language, 'auto');
  const englishContext = await browser.newContext({ locale: 'en-GB' });
  const englishPage = await englishContext.newPage();

  await englishPage.goto(`${base}/preferences`);
  await englishPage.getByRole('heading', { name: 'Sign in', exact: true }).waitFor();
  await englishPage.getByLabel('Username', { exact: true }).fill('admin');
  await englishPage.locator('#login-password').fill('123456');
  await englishPage.getByRole('button', { name: 'Sign in', exact: true }).click();
  await englishPage.getByRole('heading', { name: 'Preferences', exact: true }).waitFor();
  assert.equal(await englishPage.getByLabel('Interface language').inputValue(), 'auto');
  assert.deepEqual(await page.evaluate(() => Object.keys(localStorage)), []);
  assert.deepEqual(await page.evaluate(() => Object.keys(sessionStorage)), []);
  // The only cookies are the HttpOnly session and known device; the language never travels in cookies.
  assert.deepEqual(
    (await context.cookies()).map((cookie) => [cookie.name, cookie.httpOnly]).sort(([a], [b]) => a.localeCompare(b)),
    [
      ['manga_device', true],
      ['manga_session', true],
    ],
  );
  await englishContext.close();

  // Accounts and roles: administrators create users; the meter shows while typing.
  await page.goto(`${base}/users`);
  await page.getByRole('heading', { name: 'Usuários', exact: true }).waitFor();
  const createUser = async (username, password, role) => {
    await page.locator('#new-user-username').fill(username);
    // Leaving the password field closes the meter. Focusing the field again while it is still
    // closing can leave it hidden for good, so the field is focused only once it closed.
    await page.locator('.p-password-overlay').waitFor({ state: 'hidden' });
    await page.locator('#new-user-password').fill('');
    await page.locator('#new-user-password').pressSequentially(password);
    await page.locator('.p-password-overlay').waitFor();
    await page.locator('#new-user-password-confirmation').fill(password);
    await page.locator('#new-user-role').selectOption(role);
    await page.getByRole('button', { name: 'Criar usuário' }).click();
    await page.getByText('Usuário criado.', { exact: true }).waitFor();
    await page.waitForFunction(() => document.querySelector('#new-user-username').value === '');
  };

  await page.locator('#new-user-username').fill('leitora');
  await page.locator('#new-user-password').pressSequentially('abc');
  await page.locator('.p-password-overlay').getByText('Fraca', { exact: true }).waitFor();
  await page.screenshot({
    path: path.join(artifacts, 'desktop-users-strength.png'),
    fullPage: true,
  });
  await createUser('leitora', 'senha-leitora', 'reader');
  await createUser('curadora', 'senha-curadora', 'curator');
  await page.locator('#new-user-username').fill('LEITORA');
  await page.locator('#new-user-password').fill('123456');
  await page.locator('#new-user-password-confirmation').fill('654321');
  await page.getByText('As senhas não coincidem.', { exact: true }).waitFor();
  assert.equal(await page.getByRole('button', { name: 'Criar usuário' }).isDisabled(), true);
  await page.locator('#new-user-password-confirmation').fill('123456');
  await page.getByRole('button', { name: 'Criar usuário' }).click();
  await page.getByText('Este nome de usuário já está em uso.', { exact: true }).waitFor();
  // The only administrator offers no removal, disabling or demotion, and the API refuses them.
  const adminRole = page.getByLabel('Papel de Admin', { exact: true });

  assert.equal(await adminRole.isDisabled(), true);
  assert.equal(await adminRole.inputValue(), 'admin');
  await page.getByText('Único administrador', { exact: true }).waitFor();
  assert.equal(await page.getByRole('button', { name: 'Remover Admin', exact: true }).count(), 0);
  assert.equal(await page.getByRole('button', { name: 'Remover leitora', exact: true }).count(), 1);
  assert.equal(await page.getByRole('button', { name: 'Desativar', exact: true }).count(), 2);
  const onlyAdmin = (await (await api('/api/users')).json()).find((u) => u.role === 'admin');

  for (const [method, body] of [
    ['DELETE', undefined],
    ['PUT', JSON.stringify({ disabled: true })],
    ['PUT', JSON.stringify({ role: 'curator' })],
  ]) {
    const refused = await api(`/api/users/${onlyAdmin.id}`, {
      method,
      body,
      headers: body ? { 'Content-Type': 'application/json' } : {},
    });

    assert.equal(refused.status, 409);
    assert.equal((await refused.json()).code, 'LAST_ADMINISTRATOR');
  }

  await page.screenshot({ path: path.join(artifacts, 'desktop-users.png'), fullPage: true });

  // Sign out, a wrong password and the right one; no registration is offered.
  await page.getByRole('button', { name: 'Menu da conta de Admin' }).click();
  await page.getByRole('menuitem', { name: 'Sair' }).click();
  await page.getByRole('heading', { name: 'Entrar', exact: true }).waitFor();
  assert.equal((await api('/api/me')).status, 401);
  assert.deepEqual(await sessionCookie(context), []);
  await page.goto(`${base}/users`);
  await signIn(page, 'admin', 'senha-errada');
  await page.getByText('Usuário ou senha incorretos.', { exact: true }).waitFor();
  assert.equal(await page.locator('.p-password-overlay').count(), 0);
  await page.screenshot({ path: path.join(artifacts, 'desktop-login-error.png'), fullPage: true });
  await page.locator('#login-password').fill('123456');
  await page.getByRole('button', { name: 'Entrar', exact: true }).click();
  await page.getByRole('heading', { name: 'Usuários', exact: true }).waitFor();
  adminCookie = (await sessionCookie(context)).map((c) => `${c.name}=${c.value}`).join('');

  // Readers consume the shared library only.
  const readerContext = await browser.newContext({ locale: 'pt-BR' });
  const readerPage = await readerContext.newPage();

  await readerPage.goto(`${base}/my-library`);
  await signIn(readerPage, 'leitora', 'senha-leitora');
  await readerPage.getByRole('heading', { name: 'Minha biblioteca', exact: true }).waitFor();
  await checkNavigation(readerPage, 'reader');
  const readerNavigation = readerPage.getByRole('navigation', { name: 'Navegação principal' });

  for (const hidden of ['Downloads', 'Fontes', 'Verificações', 'Configurações do servidor', 'Usuários']) {
    assert.equal(await readerNavigation.getByRole('link', { name: hidden, exact: true }).count(), 0, hidden);
  }

  assert.equal(await readerNavigation.getByRole('link', { name: 'Buscar obras', exact: true }).count(), 0);
  // On desktop Preferências sits at the bottom of the sidebar, with the account menu.
  assert.equal(await readerPage.getByRole('link', { name: 'Preferências', exact: true }).count(), 1);

  const serverWork = (await (await api('/api/library')).json()).find((entry) => entry.id === '9007199254740993');
  const added = await readerContext.request.post(`${base}/api/me/library/entries`, { data: { libraryIds: [serverWork.libraryId] } });

  assert.equal(added.status(), 204);
  await readerPage.reload();
  const work = readerPage.locator('.manga-card a[href^="/manga/"]').first();

  await work.click();
  await readerPage.locator('.manga-details h2').first().waitFor();

  assert.equal(await readerPage.getByRole('button', { name: 'Mais ações', exact: true }).count(), 0);
  const personalControls = readerPage.locator('.work-controls > button');

  await personalControls.getByText('Remover da minha biblioteca', { exact: true }).waitFor();
  assert.deepEqual(await personalControls.allTextContents().then((labels) => labels.map((label) => label.trim())), [
    'Remover da minha biblioteca',
    'Rastreadores',
  ]);
  assert.equal(await readerPage.getByRole('button', { name: 'Atualizar detalhes do mangá' }).count(), 0);

  await readerPage.screenshot({
    path: path.join(artifacts, 'desktop-reader-manga.png'),
    fullPage: true,
  });

  const jobsBeforeReading = (await (await api('/api/downloads/history')).json()).total;

  await writeFile(controlPath, JSON.stringify({ pageCount: 5, readerImages: true }));
  await readerPage.goto(`${base}/search?query=Wire`);
  await readerPage.waitForURL(`${base}/my-library`);
  await readerPage.goto(`${base}/search/test.kotlin/9007199254740993`);
  await readerPage.waitForURL(`${base}/my-library`);
  await work.click();
  await readerPage.locator('.manga-details h2').first().waitFor();
  assert.equal(
    await readerPage.getByRole('button', { name: /^(Fazer download|Baixar 1|Deletar 1 baixado)$/ }).count(),
    0,
    'readers get no download or removal actions',
  );
  assert.equal(await readerPage.getByRole('button', { name: 'Mais ações para 1', exact: true }).count(), 1);
  assert.equal(await readerPage.getByRole('button', { name: 'Marcar 1 como lido', exact: true }).count(), 1);
  assert.equal(await readerPage.getByRole('button', { name: 'Adicionar à biblioteca do servidor' }).count(), 0);
  await readerPage.getByRole('link', { name: 'Ler 1', exact: true }).click();
  await readerPage.waitForURL((url) => url.pathname === '/read/test.kotlin/9007199254740993/chapter-1');
  const screen = readerPage.locator('app-paged-viewer .stage img');
  const loadedScreen = () =>
    readerPage.waitForFunction(() => {
      const images = [...document.querySelectorAll('app-paged-viewer .stage img')];

      return images.length > 0 && images.every((image) => image instanceof HTMLImageElement && image.complete && image.naturalWidth > 0);
    });

  const onlineImage = readerPage.locator('app-vertical-viewer').getByRole('img', { name: 'Imagem 1 de 5', exact: true });

  await onlineImage.waitFor();
  assert.match((await onlineImage.getAttribute('src')) ?? '', /^blob:/);
  assert.equal(await (await readerContext.request.get(`${base}/api/downloads`)).status(), 403);
  // The pop-up customizes this work: vertical, then paged Japanese with double page from image 2.
  await readerPage.mouse.move(640, 4);
  await readerPage.getByRole('button', { name: 'Preferências do leitor', exact: true }).click();
  const readerDialog = readerPage.getByRole('dialog', { name: 'Preferências do leitor' });

  await readerDialog.getByText('Esta obra segue o seu padrão.', { exact: false }).waitFor();
  assert.equal(await readerDialog.getByRole('radio', { name: 'Automático' }).isChecked(), true);
  await readerDialog.getByRole('radio', { name: 'Vertical (rolagem contínua)' }).check();
  await readerPage.waitForFunction(() => document.querySelectorAll('app-vertical-viewer figure').length === 5);
  await readerDialog.getByText('Personalizado para esta obra.', { exact: true }).waitFor();
  await readerDialog.getByRole('radio', { name: 'Paginado' }).check();
  await readerDialog.getByRole('checkbox', { name: 'Mostrar duas páginas lado a lado' }).check();
  await readerDialog.getByLabel('Formar pares a partir da imagem').fill('2');
  await readerDialog.getByLabel('Formar pares a partir da imagem').press('Tab');
  const effective = async (manga) =>
    (await readerContext.request.get(`${base}/api/me/reader-preferences/effective?sourceId=test.kotlin&mangaId=${manga}`)).json();
  const deadlineSave = Date.now() + 10_000;

  while ((await effective('9007199254740993')).doublePageStart !== 2) {
    assert.ok(Date.now() < deadlineSave, 'the customization is saved');
    await delay(100);
  }

  await readerDialog.getByRole('button', { name: 'Concluir', exact: true }).click();
  await readerPage.goto(`${base}/read/test.kotlin/9007199254740993/chapter-1?image=1`);
  await readerPage.getByRole('img', { name: 'Imagem 1 de 5', exact: true }).waitFor();
  assert.equal(await screen.count(), 1);
  // Japanese direction: the left side and the left arrow go forward; image 2 pairs with 3, 2 on the right.
  await readerPage.keyboard.press('ArrowLeft');
  await readerPage.waitForFunction(() => document.querySelectorAll('app-paged-viewer .stage img').length === 2);
  assert.deepEqual(await screen.evaluateAll((images) => images.map((image) => image.getAttribute('alt'))), [
    'Imagem 3 de 5',
    'Imagem 2 de 5',
  ]);
  await loadedScreen();
  await readerPage.waitForURL((url) => url.searchParams.get('image') === '2');
  await readerPage.screenshot({ path: path.join(artifacts, 'reader-online-double-page.png') });
  const customized = await effective('9007199254740993');

  assert.deepEqual(
    [customized.customized, customized.mode, customized.direction, customized.doublePage, customized.doublePageStart],
    [true, 'paged', 'rtl', true, 2],
  );
  const untouched = await effective('another-work');

  assert.deepEqual([untouched.customized, untouched.mode, untouched.doublePage], [false, 'automatic', false]);
  // Online reading created no download job.
  assert.equal((await (await api('/api/downloads/history')).json()).total, jobsBeforeReading);

  // "Apply to all works" discards the customization only after confirming.
  await readerPage.goto(`${base}/preferences?page=reader`);
  await readerPage.getByRole('heading', { name: 'Preferências', exact: true }).waitFor();
  await readerPage.getByRole('button', { name: 'Aplicar a todas as obras', exact: true }).click();
  const applyDialog = readerPage.getByRole('alertdialog', { name: 'Aplicar o padrão a todas as obras?' });

  await applyDialog.getByRole('button', { name: 'Manter personalizações', exact: true }).click();
  await applyDialog.waitFor({ state: 'hidden' });
  assert.equal((await effective('9007199254740993')).customized, true);
  await readerPage.getByRole('button', { name: 'Aplicar a todas as obras', exact: true }).click();
  await applyDialog.getByRole('button', { name: 'Descartar e aplicar', exact: true }).click();
  await readerPage.getByText('1 personalizações descartadas. Todas as obras seguem o padrão.', { exact: true }).waitFor();
  assert.equal((await effective('9007199254740993')).customized, false);

  // A verification met by a reader: ask a curator or an administrator, without the link.
  const readerVerification = await mockVerification(readerPage);

  await readerPage.goto(`${base}/read/test.kotlin/9007199254740993/chapter-1`);
  await readerPage.getByText('Peça a um curador ou administrador', { exact: false }).waitFor();
  await readerPage.getByText(/Expira às .+ \(faltam \d+ min\)\./).waitFor();
  assert.equal(await readerPage.getByRole('link', { name: 'Resolver verificação' }).count(), 0);
  await readerPage.screenshot({ path: path.join(artifacts, 'reader-verification-reader.png') });
  await readerVerification();
  await writeFile(controlPath, '{}');

  // Mihon: a reader imports a backup into their own collection, reviews it and exports it.
  const mihonBackup = (() => {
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
    const work = (url, title, chapters) =>
      bytes(
        1,
        Buffer.concat([
          long(1, 4242),
          text(2, url),
          text(3, title),
          ...chapters.map(([chapterUrl, read]) =>
            bytes(16, Buffer.concat([text(1, chapterUrl), text(2, 'Capítulo 1'), long(4, read ? 1 : 0)])),
          ),
          long(17, 0),
        ]),
      );
    const raw = Buffer.concat([
      work('/manga/9007199254740993', 'Do backup', [['/chapter/chapter-1', true]]),
      work('/manga/fora-do-catalogo', 'Fora do catálogo', []),
      bytes(2, Buffer.concat([text(1, 'Lendo'), long(2, 0)])),
      bytes(101, Buffer.concat([text(1, 'Fixture'), long(2, 4242)])),
    ]);

    return gzipSync(raw);
  })();

  const openMihonTransfer = async (target, action) => {
    await target.getByRole('button', { name: action, exact: true }).click();
    await target.getByRole('navigation', { name: action, exact: true }).getByRole('link', { name: 'Mihon', exact: true }).click();
  };

  await readerPage.goto(`${base}/my-library`);
  await openMihonTransfer(readerPage, 'Importar');
  await readerPage.getByRole('heading', { name: 'Importar do Mihon para Minha biblioteca', exact: true }).waitFor();
  await readerPage.getByText('A importação mescla os dados', { exact: false }).waitFor();
  await readerPage
    .locator('input[type="file"]')
    .setInputFiles({ name: 'app.tachibk', mimeType: 'application/octet-stream', buffer: mihonBackup });
  await readerPage.getByRole('button', { name: 'Analisar backup', exact: true }).click();
  await readerPage.getByRole('heading', { name: 'Revisão das obras', exact: true }).waitFor({ timeout: 30000 });
  await readerPage.getByText('a obra não está na Biblioteca do servidor', { exact: false }).waitFor();
  assert.equal(await readerPage.getByRole('button', { name: 'Confirmar importação', exact: true }).isDisabled(), true);
  // The catalog search offers only server works; skipping the pending one unlocks the confirmation.
  await readerPage.getByRole('button', { name: 'Escolher a obra de destino de Fora do catálogo', exact: true }).click();
  await readerPage.getByLabel('Buscar na Biblioteca do servidor').fill('Wire');
  await readerPage.getByRole('button', { name: 'Buscar', exact: true }).click();
  await readerPage
    .getByRole('button', { name: /^Usar .+ como destino$/ })
    .first()
    .waitFor();
  await readerPage.getByRole('button', { name: 'Cancelar', exact: true }).click();
  await readerPage.getByRole('button', { name: 'Pular Fora do catálogo', exact: true }).click();
  await readerPage.screenshot({ path: path.join(artifacts, 'mihon-personal-review.png'), fullPage: true });
  await readerPage.getByRole('button', { name: 'Confirmar importação', exact: true }).click();
  await readerPage.getByRole('button', { name: 'Importar', exact: true }).click();
  await readerPage.getByRole('heading', { name: 'Relatório da importação', exact: true }).waitFor({ timeout: 30000 });
  await readerPage.getByText('Obras importadas: 1', { exact: true }).waitFor();
  await readerPage.getByText('Obras puladas: 1', { exact: true }).waitFor();
  await readerPage.screenshot({ path: path.join(artifacts, 'mihon-personal-report.png'), fullPage: true });
  assert.ok((await (await readerContext.request.get(`${base}/api/me/categories`)).json()).some((category) => category.name === 'Lendo'));

  // Server import stays for curators and administrators, even by URL.
  await readerPage.goto(`${base}/server-library/mihon/import`);
  await readerPage.getByText('Essa tela não está disponível para o seu papel.', { exact: true }).waitFor();
  assert.equal(await readerPage.getByRole('heading', { name: 'Importar obras do Mihon para o servidor' }).count(), 0);

  // The export lists the works that go into the file and downloads it for this account.
  await readerPage.goto(`${base}/my-library`);
  await openMihonTransfer(readerPage, 'Exportar');
  await readerPage.getByText('Obras que entram no arquivo: 1', { exact: true }).waitFor();
  await readerPage.screenshot({ path: path.join(artifacts, 'mihon-export.png'), fullPage: true });
  const exportDownload = readerPage.waitForEvent('download');

  await readerPage.getByRole('link', { name: 'Baixar backup', exact: true }).click();
  const exported = await readFile(await (await exportDownload).path());

  assert.equal(exported[0], 0x1f);
  assert.equal(exported[1], 0x8b);
  assert.ok(gunzipSync(exported).includes(Buffer.from('/manga/9007199254740993')));
  await readerContext.close();

  // The same screens in English follow the browser before a manual preference.
  const englishReaderContext = await browser.newContext({ locale: 'en-US' });
  const englishReader = await englishReaderContext.newPage();

  await englishReader.goto(`${base}/my-library/mihon/import`);
  await signIn(englishReader, 'leitora', 'senha-leitora', true);
  await englishReader.getByRole('heading', { name: 'Import report', exact: true }).waitFor();
  await englishReader.getByText('The import merges data', { exact: false }).waitFor();
  await englishReader.getByRole('button', { name: 'New import', exact: true }).click();
  await englishReader.getByRole('heading', { name: 'Backup file', exact: true }).waitFor();
  await englishReaderContext.close();
  // Curators download but cannot reach settings, even by URL.
  const curatorContext = await browser.newContext({ locale: 'pt-BR' });
  const curatorPage = await curatorContext.newPage();

  await curatorPage.goto(`${base}/interventions/fixture-intervention`);
  // A notification link without session goes through login and back to the intervention.
  await signIn(curatorPage, 'curadora', 'senha-curadora');
  await curatorPage.waitForURL((url) => url.pathname === '/interventions/fixture-intervention');
  await checkNavigation(curatorPage, 'curator');
  const curatorVerification = await mockVerification(curatorPage);

  await curatorPage.goto(`${base}/read/test.kotlin/9007199254740993/chapter-1`);
  await curatorPage.getByText('Peça a um curador ou administrador', { exact: false }).waitFor();
  assert.equal(
    await curatorPage.getByRole('link', { name: 'Resolver verificação' }).getAttribute('href'),
    '/interventions/fixture-verification',
  );
  await curatorVerification();
  await curatorPage.goto(`${base}/settings?page=diagnostics`);
  await curatorPage.getByText('Essa tela não está disponível para o seu papel.', { exact: true }).waitFor();
  await curatorPage.waitForURL((url) => url.pathname === '/my-library');
  const curatorApi = curatorContext.request;

  // The server catalog import opens for curators from the server library.
  await curatorPage.goto(`${base}/server-library`);
  await openMihonTransfer(curatorPage, 'Importar');
  await curatorPage.getByRole('heading', { name: 'Importar obras do Mihon para o servidor', exact: true }).waitFor();
  await curatorPage.getByText('obras já cadastradas são mantidas', { exact: false }).waitFor();
  await curatorPage.screenshot({ path: path.join(artifacts, 'mihon-server-upload.png'), fullPage: true });
  await curatorPage
    .locator('input[type="file"]')
    .setInputFiles({ name: 'app.tachibk', mimeType: 'application/octet-stream', buffer: mihonBackup });
  await curatorPage.getByRole('button', { name: 'Analisar backup', exact: true }).click();
  await curatorPage.getByRole('heading', { name: 'Revisão das obras', exact: true }).waitFor({ timeout: 30000 });
  // The existing work is kept; the other one would enter the catalog as a new work.
  await curatorPage.getByText('obra nova no catálogo', { exact: false }).waitFor();
  // Server review searches an installed source.
  await curatorPage.getByRole('button', { name: 'Escolher a obra de destino de Fora do catálogo', exact: true }).click();
  await curatorPage.getByLabel('Fonte', { exact: true }).selectOption('test.kotlin');
  await curatorPage.getByLabel('Buscar na fonte').fill('Wire');
  await curatorPage.getByRole('button', { name: 'Buscar', exact: true }).click();
  await curatorPage
    .getByRole('button', { name: /^Usar .+ como destino$/ })
    .first()
    .waitFor();
  await curatorPage.getByRole('button', { name: 'Cancelar', exact: true }).click();
  await curatorPage.screenshot({ path: path.join(artifacts, 'mihon-server-review.png'), fullPage: true });
  await curatorPage.getByRole('button', { name: 'Confirmar importação', exact: true }).click();
  await curatorPage.getByRole('button', { name: 'Importar', exact: true }).click();
  await curatorPage.getByRole('heading', { name: 'Relatório da importação', exact: true }).waitFor({ timeout: 30000 });
  await curatorPage.getByText('Obras importadas: 2', { exact: true }).waitFor();
  await curatorPage.getByText('Obras novas no catálogo: 1', { exact: true }).waitFor();
  await curatorPage.getByText('Obras com dados pessoais', { exact: false }).waitFor();
  await curatorPage.screenshot({ path: path.join(artifacts, 'mihon-server-report.png'), fullPage: true });
  await curatorPage.getByRole('button', { name: 'Nova importação', exact: true }).click();
  await curatorPage.getByRole('heading', { name: 'Arquivo de backup', exact: true }).waitFor();

  assert.equal((await curatorApi.get(`${base}/api/storage`)).status(), 403);
  assert.equal((await curatorApi.post(`${base}/api/catalog/test.kotlin/9007199254740993/details`)).status(), 200);
  const requested = await curatorApi.post(`${base}/api/downloads`, {
    data: { sourceId: 'test.kotlin', mangaId: '9007199254740993', chapterIds: ['chapter-1'] },
  });

  assert.equal(requested.status(), 200, await requested.text());
  await curatorPage.goto(`${base}/downloads`);
  await curatorPage.getByRole('heading', { name: 'Downloads' }).first().waitFor();
  const curatorNavigation = curatorPage.getByRole('navigation', { name: 'Navegação principal' });

  assert.equal(await curatorNavigation.getByRole('link', { name: 'Configurações' }).count(), 0);
  assert.equal(await curatorNavigation.getByRole('link', { name: 'Usuários' }).count(), 0);
  await curatorPage.getByRole('button', { name: 'Menu da conta de curadora' }).click();
  await curatorPage.getByRole('menuitem', { name: 'Sair' }).click();
  await curatorPage.getByRole('heading', { name: 'Entrar', exact: true }).waitFor();
  await curatorPage.goto(`${base}/downloads`);
  await curatorPage.getByRole('heading', { name: 'Entrar', exact: true }).waitFor();
  await curatorContext.close();
  // The same links, admin guard and API requests work under the deployment prefix.
  await new Promise((resolve) => portServer.listen(0, '127.0.0.1', resolve));
  const prefixedPort = portServer.address().port;

  await new Promise((resolve) => portServer.close(resolve));
  const prefix = '/mounted';
  const prefixedBase = `http://127.0.0.1:${prefixedPort}${prefix}`;
  const prefixedBackend = launchBackend(project, path.join(owned, 'prefixed'), prefixedPort, ['--manga.scheduler-enabled=false'], prefix);

  children.push(prefixedBackend.child);
  await prefixedBackend.waitUntilReady();
  const prefixedContext = await browser.newContext({ locale: 'pt-BR', viewport: { width: 1440, height: 1000 } });
  const prefixedPage = await prefixedContext.newPage();

  await prefixedPage.goto(`${prefixedBase}/settings?page=maintenance`);
  await prefixedPage.getByRole('heading', { name: 'Crie o administrador', exact: true }).waitFor();
  await prefixedPage.getByLabel('Nome de usuário', { exact: true }).fill('Admin');
  await prefixedPage.locator('#setup-password').fill('123456');
  await prefixedPage.locator('#setup-password-confirmation').fill('123456');
  await prefixedPage.getByRole('button', { name: 'Criar administrador', exact: true }).click();
  await prefixedPage.waitForURL((url) => url.pathname !== `${prefix}/setup`);
  await prefixedPage.goto(`${prefixedBase}/settings?page=maintenance`);
  await prefixedPage.waitForURL((url) => url.pathname === `${prefix}/settings` && url.searchParams.get('page') === 'maintenance');
  const prefixedNav = prefixedPage.getByRole('navigation', { name: 'Seções das configurações do servidor' });

  await prefixedNav.getByRole('link', { name: 'Catálogo e repositórios' }).click();
  await prefixedPage.waitForURL((url) => url.pathname === `${prefix}/settings` && url.searchParams.get('page') === 'catalog');
  assert.equal(await prefixedPage.getByLabel('Validade das buscas (minutos)').inputValue(), '30');
  await prefixedContext.close();
  assert.deepEqual(errors, []);
  assert.deepEqual(cspViolations, [], 'content security policy violations');
  assert.deepEqual(foreignRequests, []);
  const report = {
    application: 'Ktor + stdio runner + controlled source',
    search: true,
    selection: true,
    temporaryDiscoveryAndExplicitLibrary: true,
    conditionalInternalDownloadLinks: true,
    forcedRuntimeRequestsCounted: true,
    independentDetailsAndChapterRefresh: true,
    chapterSelectionReconciled: true,
    persistedIndependentTtls: true,
    coverDecodedThroughApplicationApi: true,
    storedLibraryCoverWithoutSource: true,
    libraryCoverRefreshSucceedsAndFailsSafely: true,
    storageUsageAndConfirmedCleanup: true,
    processingDoesNotShowCompletedProgress: true,
    idempotentApiCoveredSeparately: true,
    sourcePreference: true,
    identityInputCleared: true,
    persistedFalseSettings: true,
    queueActions: true,
    sseReconnect: true,
    recoverableFilterFailure: true,
    controlledWarningPresentation: true,
    controlledWaitingAndExpiredViews: true,
    responsiveLayout: true,
    languagePreferenceInServerDatabase: true,
    languageSurvivesReloadOtherBrowserAndRestart: true,
    automaticUsesEachBrowser: true,
    allRoutesInBothLanguages: true,
    languageReadAndWriteFailuresRecover: true,
    onlyApplicationRequests: true,
    firstRunSetup: true,
    signInWrongAndRight: true,
    readerWithoutCuration: true,
    readerSearchesAndReadsOnline: true,
    readerLayoutsAndWorkCustomization: true,
    applyDefaultToAllWorks: true,
    downloadedCbzWithoutSource: true,
    verificationNoticeByRole: true,
    curatorDownloadsWithoutSettings: true,
    administratorCreatesUsersWithStrengthMeter: true,
    interventionLinkThroughLogin: true,
    logout: true,
    pageErrors: errors,
    environmentInjectedOrigins: [...injectedOrigins],
  };

  await writeFile(path.join(artifacts, 'report.json'), JSON.stringify(report, null, 2));
  process.stdout.write('UI smoke passed: real API flow, reconnect, settings, source preferences, actions and responsive warning view.\n');
} catch (error) {
  console.error(error);
  const failedPage = browser?.contexts()[0]?.pages()[0];

  if (failedPage) {
    await failedPage.screenshot({ path: path.join(artifacts, 'failure.png'), fullPage: true });
    await writeFile(path.join(artifacts, 'failure.html'), await failedPage.content());
  }

  await writeFile(path.join(artifacts, 'failure.txt'), String(error.stack ?? error));

  throw error;
} finally {
  await browser?.close();

  for (const child of children.reverse()) {
    if (child.exitCode === null && child.signalCode === null) {
      child.kill();
      await Promise.race([new Promise((resolve) => child.once('exit', resolve)), delay(5000)]);

      if (child.exitCode === null && child.signalCode === null) {
        child.kill('SIGKILL');
      }
    }
  }

  const target = path.resolve(owned);

  assert.ok(target.startsWith(path.resolve(tmpdir()) + path.sep) && path.basename(target).startsWith('manga-ui-'));
  await rm(target, { recursive: true, force: true, maxRetries: 5, retryDelay: 100 });
}
