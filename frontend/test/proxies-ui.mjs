import assert from 'node:assert/strict';
import { existsSync } from 'node:fs';
import { mkdtemp, rm } from 'node:fs/promises';
import { createServer } from 'node:http';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { chromium } from 'playwright';
import { watchContentSecurity } from './content-security.mjs';
import { launchBackend } from './runner-fixture.mjs';

const project = path.resolve(fileURLToPath(new URL('../../', import.meta.url)));
const directory = await mkdtemp(path.join(tmpdir(), 'manga-proxies-ui-'));
const proxy = createServer((request, response) => {
  assert.equal(request.method, 'HEAD');
  response.writeHead(204).end();
});

await new Promise((done) => proxy.listen(0, '127.0.0.1', done));
const portHolder = createServer();

await new Promise((done) => portHolder.listen(0, '127.0.0.1', done));
const { port } = portHolder.address();

await new Promise((done) => portHolder.close(done));
const base = `http://127.0.0.1:${port}`;
const backend = launchBackend(project, directory, port, [
  '--manga.scheduler-enabled=false',
  `--manga.public-url=${base}`,
  '--manga.runner-releases.api-base=http://127.0.0.1:9/',
]);
let browser;

try {
  await backend.waitUntilReady();
  const login = await fetch(base + '/api/setup', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Origin: base },
    body: JSON.stringify({ username: 'admin', password: 'admin-password' }),
  });

  assert.equal(login.status, 200);
  const token = login.headers
    .getSetCookie()
    .find((value) => value.startsWith('manga_session='))
    .split(';')[0]
    .slice('manga_session='.length);
  const chrome = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe';
  const executablePath = process.env.MANGA_BROWSER_EXECUTABLE || (process.platform === 'win32' && existsSync(chrome) ? chrome : undefined);

  browser = await chromium.launch({ headless: true, ...(executablePath ? { executablePath } : {}) });
  const cspViolations = watchContentSecurity(browser);
  const open = async (locale) => {
    const context = await browser.newContext({ baseURL: base, viewport: { width: 1280, height: 900 }, locale });

    await context.addCookies([{ name: 'manga_session', value: token, url: base }]);
    const page = await context.newPage();

    await page.goto(base + '/settings?page=proxies');
    await page.getByRole('heading', { name: 'Proxies', exact: true }).first().waitFor();

    return { context, page };
  };

  const pt = await open('pt-BR');

  await pt.page.getByRole('button', { name: 'Adicionar proxy' }).click();
  await pt.page.getByLabel('Nome', { exact: true }).fill('Local');
  await pt.page.getByLabel('Endereço do proxy HTTP').fill(`http://127.0.0.1:${proxy.address().port}`);
  const address = pt.page.getByLabel('Endereço do proxy HTTP');
  const username = pt.page.getByLabel('Usuário do proxy');
  const password = pt.page.getByLabel('Senha do proxy', { exact: true });
  const warning = pt.page.getByText('O usuário e a senha trafegam até o proxy HTTP sem TLS.');
  const [addressBox, usernameBox, passwordBox, warningBox] = await Promise.all(
    [address, username, password, warning].map((field) => field.boundingBox()),
  );

  // Beside the settings menu the form is narrower than 44rem: the address takes its own row and
  // the credentials share the next one.
  assert.ok(addressBox.y + addressBox.height <= usernameBox.y && Math.abs(usernameBox.y - passwordBox.y) < 2);
  assert.ok(warningBox.y - (passwordBox.y + passwordBox.height) < 24, 'the warning stays close to the password field');

  await pt.page.setViewportSize({ width: 390, height: 844 });
  const [mobileAddress, mobileUsername, mobilePassword] = await Promise.all(
    [address, username, password].map((field) => field.boundingBox()),
  );

  assert.ok(mobileAddress.y < mobileUsername.y && mobileUsername.y < mobilePassword.y, 'narrow forms stack in reading order');
  assert.ok(mobilePassword.x + mobilePassword.width <= 390, 'the password field fits the viewport');
  await pt.page.setViewportSize({ width: 1280, height: 900 });

  const tested = pt.page.waitForResponse((result) => result.url().endsWith('/api/settings/proxies/test'));

  await pt.page.getByRole('button', { name: 'Testar', exact: true }).click();
  assert.equal((await tested).status(), 200);
  await pt.page
    .getByRole('status')
    .filter({ hasText: /Proxy conectado em/ })
    .waitFor();
  const before = await pt.page.request.get('/api/settings/proxies');

  assert.equal((await before.json()).proxies.length, 0);
  await pt.page.getByRole('button', { name: 'Salvar', exact: true }).click();
  await pt.page.getByText('Proxies salvos.', { exact: true }).waitFor();
  await pt.context.close();

  const en = await open('en-US');

  await en.page.getByRole('button', { name: 'Add proxy' }).waitFor();
  assert.equal(await en.page.getByLabel('Name', { exact: true }).inputValue(), 'Local');
  await en.page.getByText('The username and password are sent to the HTTP proxy without TLS.').waitFor();
  await en.context.close();
  assert.deepEqual(cspViolations, [], 'content security policy violations');
  console.log('Proxy screens rendered in pt-BR and en-US. A draft was tested before saving.');
} finally {
  await browser?.close();
  proxy.closeAllConnections();
  await new Promise((done) => proxy.close(done));

  if (backend.child.exitCode === null && backend.child.signalCode === null) {
    const exited = new Promise((done) => backend.child.once('exit', done));

    backend.child.kill();
    await exited;
  }

  assert.ok(directory.startsWith(path.join(tmpdir(), 'manga-proxies-ui-')));
  await rm(directory, { recursive: true, force: true, maxRetries: 5, retryDelay: 100 });
}
