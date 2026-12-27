/* global document, HTMLImageElement -- evaluated only inside the test browser. */
// Reading progress against the real application and a fixture runner: partial reading resumed in
// another browser, completion in paged and vertical modes, stale saves, failed images, manual
// marks, two users, the library and both interface languages.
import assert from 'node:assert/strict';
import { existsSync } from 'node:fs';
import { mkdir, mkdtemp, rm, writeFile } from 'node:fs/promises';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { launchBackend, storeControlledSource } from './runner-fixture.mjs';
import { fileURLToPath } from 'node:url';
import { chromium } from 'playwright';
import { watchContentSecurity } from './content-security.mjs';

const project = path.resolve(fileURLToPath(new URL('../../', import.meta.url)));
const owned = await mkdtemp(path.join(tmpdir(), 'manga-progress-'));
const artifacts = path.join(project, '.build/progress-ui');
const children = [];
const delay = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const freePort = async () => {
  const server = createServer();

  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const { port } = server.address();

  await new Promise((resolve) => server.close(resolve));

  return port;
};
/** Polls [read] until [accept] holds, failing after [timeout]. */
const until = async (read, accept, message, timeout = 10_000) => {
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
let browser;
const statusOnly = process.argv.includes('--status-filters');
const historyOnly = process.argv.includes('--history');
const updatesOnly = process.argv.includes('--updates');

await mkdir(artifacts, { recursive: true });
const headers = path.join(owned, 'business/distribution-credentials');

await mkdir(headers, { recursive: true });
await writeFile(path.join(headers, 'headers.json'), JSON.stringify({ version: 1, migrationComplete: true, entries: {} }));

try {
  const controlPath = path.join(owned, 'source-control.json');

  await writeFile(
    controlPath,
    JSON.stringify({
      pageCount: 4,
      readerImages: true,
      chapterCount: statusOnly ? 21 : 3,
      ...(updatesOnly ? { publicationStatus: 'ongoing' } : {}),
    }),
  );
  await storeControlledSource(project, path.join(owned, 'business'), { control: controlPath });
  const port = await freePort();
  const base = `http://127.0.0.1:${port}`;
  const backend = launchBackend(project, owned, port, [
    `--manga.scheduler-enabled=${statusOnly || updatesOnly}`,
    ...(updatesOnly ? ['--manga.chapter-check-delay-ms=250'] : []),
    `--manga.public-url=${base}`,
    '--manga.sqlite.migration-locations=classpath:db/migration,filesystem:' +
      path.join(project, 'backend/server/src/test/resources/db/ui-smoke').replaceAll('\\', '/') +
      (updatesOnly ? ',filesystem:' + path.join(project, 'backend/server/src/test/resources/db/updates-ui').replaceAll('\\', '/') : ''),
  ]);

  children.push(backend.child);
  await backend.waitUntilReady();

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

    // The keyboard navigation scenarios use paged mode with the tall image fixture.
    if (!updatesOnly && !statusOnly) {
      const account = caller(await signIn('/auth/login', username, `${username}-password`));
      const preferences = await account('/api/me/reader-preferences', {
        method: 'PUT',
        body: JSON.stringify({ mode: 'paged', direction: 'rtl', doublePage: false, doublePageStart: 1, fit: 'width' }),
      });

      assert.equal(preferences.status, 200);
    }
  }

  const anaCookie = await signIn('/auth/login', 'ana', 'ana-password');
  const ana = caller(anaCookie);
  const progress = async (as = ana) => (await as(`/api/me/reading-progress?sourceId=${WORK.sourceId}&mangaId=${WORK.mangaId}`)).body;
  const chapterState = async (number, as = ana) =>
    (await progress(as)).chapters.find((chapter) => chapter.chapterId === `chapter-${number}`);

  const chrome = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe';
  const executablePath = process.env.MANGA_BROWSER_EXECUTABLE || (process.platform === 'win32' && existsSync(chrome) ? chrome : undefined);

  browser = await chromium.launch({ headless: true, ...(executablePath ? { executablePath } : {}) });
  const cspViolations = watchContentSecurity(browser);
  const errors = [];
  const open = async (username, locale) => {
    const context = await browser.newContext({ viewport: { width: 1280, height: 900 }, locale });

    if (username === 'bia') {
      await context.addInitScript(() => {
        const { EventSource, MessageEvent, document } = globalThis;

        globalThis.EventSource = class extends EventSource {
          constructor(url, options) {
            super(url, options);

            if (new URL(url, document.baseURI).pathname === new URL('api/events', document.baseURI).pathname) {
              document.addEventListener('fixture-download-snapshot', (event) =>
                this.dispatchEvent(new MessageEvent('snapshot', { data: JSON.stringify(event.detail) })),
              );
            }
          }
        };
      });
    }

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
  const saveWork = async (account = admin) => {
    const saved = await until(
      async () => {
        const search = await account(`/api/catalog/${WORK.sourceId}/search`, {
          method: 'POST',
          body: '{"query":"Wire","forceRefresh":true}',
        });

        if (search.status !== 200) return search;

        return account(`/api/library/${WORK.sourceId}/${WORK.mangaId}`, { method: 'PUT', body: '{}' });
      },
      ({ status }) => status === 200,
      'the controlled work is saved to the server library',
    );

    return saved.body.manga.libraryId;
  };
  const openWork = async (page, libraryId) => {
    await page.goto(`${base}/manga/${WORK.sourceId}/${libraryId}`);
    await page
      .locator('.manga-details h2')
      .first()
      .waitFor()
      .catch(async (error) => {
        throw new Error(`Details failed at ${page.url()} (${errors.join('; ')}): ${await page.locator('body').innerText()}`, {
          cause: error,
        });
      });
  };
  const loadedScreen = (page) =>
    page.waitForFunction(() => {
      const images = [...document.querySelectorAll('app-paged-viewer .stage img')];

      return images.length > 0 && images.every((image) => image instanceof HTMLImageElement && image.complete && image.naturalWidth > 0);
    });

  if (updatesOnly) {
    const owner = await open('ana', 'pt-BR');
    const other = await open('bia', 'pt-BR');
    const bia = caller(await signIn('/auth/login', 'bia', 'bia-password'));
    const catalog = '/api/catalog/' + WORK.sourceId;

    const saved = await until(
      async () => {
        const search = await bia(catalog + '/search', { method: 'POST', body: JSON.stringify({ query: 'Wire', page: 1 }) });

        if (search.status !== 200) return search;

        const details = await bia(catalog + '/' + WORK.mangaId + '/details', { method: 'POST' });

        return details.status === 200 ? bia('/api/library/' + WORK.sourceId + '/' + WORK.mangaId, { method: 'PUT', body: '{}' }) : details;
      },
      ({ status }) => status === 200,
      'the controlled work is saved with its baseline',
    );

    assert.equal(saved.status, 200, JSON.stringify(saved.body));
    const [{ libraryId }] = (await bia('/api/library')).body;
    const linked = await ana('/api/me/library/entries', { method: 'POST', body: JSON.stringify({ libraryIds: [libraryId] }) });

    assert.equal(linked.status, 204);
    const personal = await owner.context.newPage();
    const unrelated = await other.context.newPage();
    const requests = { owner: 0, other: 0 };
    const ownerSorts = [];

    for (const [page, account] of [
      [personal, 'owner'],
      [unrelated, 'other'],
    ]) {
      await page.goto(base + '/my-library');
      await page.locator('.desktop-connection:not(.offline)').waitFor();
      page.on('request', (request) => {
        const url = new URL(request.url());

        if (url.pathname === '/api/me/library') {
          requests[account]++;

          if (account === 'owner') ownerSorts.push(url.searchParams.get('sort'));
        }
      });
    }

    const sortControl = personal.getByRole('combobox', { name: 'Ordenar por' });

    await sortControl.waitFor();
    assert.equal(await sortControl.inputValue(), 'latest-release');
    await sortControl.selectOption('title-desc');
    await until(
      () => ownerSorts.at(-1),
      (sort) => sort === 'title-desc',
      'explicit library sort',
    );

    for (const { page } of [owner, other]) {
      await page.goto(base + '/updates');
      await page.getByText('Nenhuma atualização para os filtros selecionados.').waitFor();
      await page.locator('.desktop-connection:not(.offline)').waitFor();
    }

    const before = { ...requests };

    await writeFile(
      controlPath,
      JSON.stringify({ pageCount: 4, readerImages: true, chapterCount: 35, holdReaderImages: true, publicationStatus: 'ongoing' }),
    );
    const checked = await admin('/api/automation/checks/run', {
      method: 'POST',
      body: JSON.stringify({ libraryId }),
    });

    assert.equal(checked.status, 200);
    const notice = owner.page.getByRole('button', { name: '32 capítulos novos' });

    await notice.waitFor({ timeout: 20_000 });
    await until(
      () => requests.owner,
      (count) => count > before.owner,
      'the owning personal library reloads',
    );
    assert.equal(requests.other, before.other);
    assert.equal(ownerSorts.at(-1), 'title-desc');
    assert.equal((await bia('/api/me/updates')).body.items.length, 0);
    assert.equal(await other.page.getByRole('button', { name: /capítulos novos/ }).count(), 0);
    await notice.click();

    const rows = owner.page.locator('.chapters-day li');
    const firstPage = (await ana('/api/me/updates')).body;
    const nextPage = (await ana('/api/me/updates?cursor=' + encodeURIComponent(firstPage.nextCursor))).body;
    const { chapterId, chapterName } = nextPage.items[0];
    const chapter = rows.filter({ has: owner.page.getByText(chapterName, { exact: true }) });

    await rows.first().waitFor();
    assert.equal(await rows.count(), 30);
    const cover = rows.first().locator('.chapters-cover img');

    await cover.waitFor();
    assert.match(await cover.getAttribute('src'), /\/api\/library\/entries\/.+\/cover/);
    assert.equal(await chapter.count(), 0);
    const position = await ana('/api/me/reading-progress/position', {
      method: 'PUT',
      body: JSON.stringify({ ...WORK, chapterId, sourcePage: 2, part: 1, imageIndex: 2, baseRevision: 0 }),
    });

    assert.equal(position.status, 200, JSON.stringify(position.body));
    const started = await ana('/api/me/updates?statuses=started');

    assert.equal(started.status, 200, JSON.stringify(started.body));
    assert.deepEqual(
      started.body.items.map((item) => item.chapterId),
      [chapterId],
      JSON.stringify(position.body),
    );
    const select = owner.page.locator('app-chapter-status-filter').getByRole('combobox', { name: 'Status', exact: true });

    await select.focus();
    await select.press('ArrowDown');
    const filtered = owner.page.waitForResponse((response) => {
      const url = new URL(response.url());

      return url.pathname === '/api/me/updates' && url.searchParams.get('statuses') === 'started';
    });

    await owner.page.getByRole('listbox').getByRole('option').getByText('Iniciados', { exact: true }).click();
    await select.press('Escape');
    assert.equal((await filtered).status(), 200);
    await chapter.getByRole('button', { name: `Baixar ${chapterName}`, exact: true }).waitFor();
    assert.equal(await chapter.getByText('Não baixado', { exact: true }).count(), 0);
    assert.equal(await rows.count(), 1);

    assert.equal(await other.page.locator('.chapters-day li').count(), 0);
    assert.equal((await bia('/api/me/library/entries', { method: 'POST', body: JSON.stringify({ libraryIds: [libraryId] }) })).status, 204);
    await other.page.reload();
    await other.page.getByRole('button', { name: 'Carregar mais', exact: true }).click();
    const curatorChapter = other.page.locator('.chapters-day li').filter({ has: other.page.getByText(chapterName, { exact: true }) });
    const admission = other.page.waitForResponse((response) => {
      const url = new URL(response.url());

      return url.pathname === '/api/downloads' && response.request().method() === 'POST';
    });

    await curatorChapter.getByRole('button', { name: `Baixar ${chapterName}`, exact: true }).click();
    assert.equal((await admission).status(), 200);
    await chapter.getByRole('progressbar', { name: 'Na fila', exact: true }).waitFor({ timeout: 15_000 });
    await writeFile(controlPath, JSON.stringify({ pageCount: 4, readerImages: true, chapterCount: 35 }));
    await chapter.getByRole('img', { name: `${chapterName} baixado`, exact: true }).waitFor({ timeout: 60_000 });
    await chapter.getByRole('button', { name: `Mais ações para ${chapterName}`, exact: true }).click();
    const sourceLink = owner.page.getByRole('menuitem', { name: 'Abrir no site externo', exact: true });

    await sourceLink.waitFor();
    await until(
      () => sourceLink.locator('a').getAttribute('href'),
      (url) => url === `https://fixture.invalid/${chapterName}`,
      'the chapter menu links to the chapter',
    );
    await owner.page.keyboard.press('Escape');
    await chapter.getByRole('button', { name: `Marcar ${chapterName} como lido`, exact: true }).click();
    await until(
      async () => (await chapterState(Number(chapterName)))?.state,
      (state) => state === 'read',
      'mark read from the feed',
    );

    const measureRow = async (path, width) => {
      await owner.page.setViewportSize({ width, height: 900 });
      await owner.page.goto(base + path);
      const row = owner.page.locator('.chapters-day li').first();

      await row.waitFor();
      const actions = row.locator('.chapters-actions');
      const updates = path === '/updates';

      assert.equal(await actions.getByRole('button').count(), updates ? 3 : 1);
      assert.equal(await actions.locator('time').count(), updates ? 0 : 1);

      return row.evaluate((entry) => {
        const heading = entry.closest('section').querySelector('h2');
        const list = entry.parentElement;
        const cover = entry.querySelector('.chapters-cover');
        const content = entry.querySelector('.chapters-entry');
        const actions = entry.querySelector('.chapters-actions');
        const { width, height } = cover.getBoundingClientRect();

        return {
          cover: { width, height },
          headingFont: globalThis.getComputedStyle(heading).fontSize,
          border: globalThis.getComputedStyle(list).borderRadius,
          padding: globalThis.getComputedStyle(content).padding,
          actionsBelow: actions.getBoundingClientRect().top >= content.getBoundingClientRect().bottom - 1,
        };
      });
    };

    for (const width of [1280, 390]) {
      const updatesRow = await measureRow('/updates', width);
      const historyRow = await measureRow('/history', width);

      assert.deepEqual(updatesRow, historyRow);
    }

    const scheduleRelease = async (fixedDays) => {
      const result = await admin(`/api/library/entries/${libraryId}/check-schedule`, {
        method: 'PUT',
        body: JSON.stringify({ mode: 'FIXED', fixedDays }),
      });

      assert.equal(result.status, 200, JSON.stringify(result.body));
      assert.match(result.body.predictedDate, /^\d{4}-\d{2}-\d{2}$/);

      return result.body.predictedDate;
    };
    const firstRelease = await scheduleRelease(1);

    await owner.page.setViewportSize({ width: 1280, height: 900 });
    await owner.page.goto(base + '/updates');
    const calendarButton = owner.page.getByRole('button', { name: 'Calendário', exact: true });
    const showCalendar = async (predictedDate) => {
      const loading = owner.page.waitForResponse((response) => new URL(response.url()).pathname === '/api/me/updates/calendar');

      const isCalendar = (url) => url.pathname === '/api/me/updates/calendar';
      let answer;
      const held = new Promise((resolve) => (answer = resolve));

      // While the forecasts load, the grid days and the list show skeletons.
      await owner.page.route(
        isCalendar,
        async (route) => {
          await held;
          await route.continue();
        },
        { times: 1 },
      );
      await calendarButton.click();
      const calendar = owner.page.getByRole('dialog', { name: 'Próximos lançamentos' });

      await calendar.locator('.calendar-skeleton').waitFor();
      assert.ok((await calendar.locator('.calendar-grid p-skeleton').count()) >= 28);
      assert.equal(await calendar.locator('.calendar-day').count(), 0);
      answer();
      const response = await loading;
      const forecasts = await response.json();

      assert.equal(response.status(), 200, JSON.stringify(forecasts));
      assert.equal(forecasts.items.find((item) => item.libraryId === libraryId)?.predictedDate, predictedDate, JSON.stringify(forecasts));
      await calendar.locator('.calendar-skeleton').waitFor({ state: 'detached' });
      const { monthOffset, daysAhead, upcomingThisMonth } = await owner.page.evaluate((at) => {
        const today = new Date();
        const [year, month, day] = at.split('-').map(Number);
        const forecast = new Date(year, month - 1, day);
        const midnight = (date) => new Date(date.getFullYear(), date.getMonth(), date.getDate());

        return {
          monthOffset: (forecast.getFullYear() - today.getFullYear()) * 12 + forecast.getMonth() - today.getMonth(),
          daysAhead: Math.round((midnight(forecast) - midnight(today)) / 86_400_000),
          upcomingThisMonth: Array.from(
            { length: 8 },
            (_, offset) => new Date(today.getFullYear(), today.getMonth(), today.getDate() + offset),
          ).filter((day) => day.getMonth() === today.getMonth()).length,
        };
      }, predictedDate);
      const work = calendar.getByRole('link', { name: 'Wire round trip', exact: true });
      const heading = calendar.locator('[data-calendar-day]');

      await calendar.getByRole('button', { name: 'Mês anterior' }).waitFor();
      assert.equal(await calendar.getByRole('button', { name: 'Mês anterior' }).isDisabled(), true);
      assert.equal(await calendar.locator('[aria-current="date"]').count(), 1);
      // Without a selected date the list covers today and the next seven days, shown in bold.
      await heading.filter({ hasText: 'Hoje e próximos 7 dias' }).waitFor();
      assert.equal(await calendar.locator('.calendar-day.calendar-upcoming').count(), upcomingThisMonth);

      if (daysAhead < 8) {
        await work.waitFor();
      } else {
        await calendar.getByText('Nenhuma previsão de lançamento para hoje e os próximos 7 dias.', { exact: true }).waitFor();
        assert.equal(await work.count(), 0);
      }

      for (let month = 0; month < monthOffset; month++) {
        await calendar.getByRole('button', { name: 'Próximo mês' }).click();
      }

      const marker = calendar.getByRole('button', { name: /^Mostrar lançamentos de / });
      const notice = calendar.locator('p-message.p-message-warn.p-message-outlined');

      await notice.waitFor();
      const noticeTopInset = await notice.evaluate((element) => {
        const content = element.closest('.p-dialog-content');

        return element.getBoundingClientRect().top - content.getBoundingClientRect().top;
      });

      assert.ok(noticeTopInset >= 8, 'the warning outline has room above it inside the dialog');
      const status = calendar.getByRole('combobox', { name: 'Status', exact: true });

      await status.waitFor({ state: 'attached' });
      const statusLabelId = await status.getAttribute('aria-labelledby');
      const statusLabel = calendar.locator('span.muted').filter({ hasText: /^Status$/ });

      await statusLabel.waitFor();
      assert.equal(await statusLabel.getAttribute('id'), statusLabelId);
      await marker.press('Enter');
      await calendar.locator('[data-calendar-day]:not([data-calendar-day="upcoming"]):focus').waitFor();
      await work.waitFor();
      assert.equal(await marker.getAttribute('aria-pressed'), 'true');
      assert.equal(await calendar.locator('.calendar-day.calendar-upcoming').count(), 0);
      const cover = work.locator('img');

      assert.equal(await work.getAttribute('href'), `/manga/${WORK.sourceId}/${libraryId}`);
      await cover.evaluate((image) => image.decode());
      const rowBounds = await work.boundingBox();
      const coverBounds = await cover.boundingBox();
      const rem = await cover.evaluate(() => Number.parseFloat(globalThis.getComputedStyle(document.documentElement).fontSize));

      assert.ok(rowBounds && coverBounds, 'the work and its cover are visible');
      assert.ok(coverBounds.width > 0 && coverBounds.width <= 2 * rem + 1, `cover width: ${coverBounds.width}px at ${rem}px/rem`);
      assert.ok(coverBounds.height > 0 && coverBounds.height <= 3 * rem + 1, `cover height: ${coverBounds.height}px at ${rem}px/rem`);
      assert.ok(coverBounds.x >= rowBounds.x && coverBounds.y >= rowBounds.y, 'the cover starts inside its own row');
      assert.ok(coverBounds.x + coverBounds.width <= rowBounds.x + rowBounds.width);
      assert.ok(coverBounds.y + coverBounds.height <= rowBounds.y + rowBounds.height);

      // Selecting the selected date again returns to the next seven days.
      await marker.click();
      await heading.filter({ hasText: 'Hoje e próximos 7 dias' }).waitFor();
      assert.equal(await marker.getAttribute('aria-pressed'), 'false');
      assert.equal(await work.count(), daysAhead < 8 ? 1 : 0);

      await calendar
        .getByRole('button', { name: /^Selecionar / })
        .first()
        .click();
      await calendar.getByText('Nenhuma previsão de lançamento para esta data.', { exact: true }).waitFor();
      assert.equal(await work.count(), 0);

      return calendar;
    };
    const desktopCalendar = await showCalendar(firstRelease);
    const layoutFor = (calendar) =>
      calendar.locator('.calendar-layout').evaluate((element) => globalThis.getComputedStyle(element).gridTemplateColumns);

    assert.equal((await layoutFor(desktopCalendar)).split(' ').length, 2);
    await desktopCalendar.getByRole('button', { name: 'Fechar calendário' }).click();
    await desktopCalendar.waitFor({ state: 'hidden' });

    const rescheduled = await scheduleRelease(35);

    assert.notEqual(rescheduled, firstRelease);
    await owner.page.setViewportSize({ width: 390, height: 900 });
    const mobileCalendar = await showCalendar(rescheduled);

    assert.equal((await layoutFor(mobileCalendar)).split(' ').length, 1);
    await mobileCalendar.getByRole('button', { name: 'Fechar calendário' }).click();

    assert.deepEqual(errors, []);
    assert.deepEqual(cspViolations, [], 'content security policy violations');
    console.log('Chapter updates UI: passed');
  } else if (historyOnly) {
    const first = await open('ana', 'pt-BR');

    const libraryId = await saveWork();

    await openWork(first.page, libraryId);

    assert.equal((await ana('/api/me/library/entries', { method: 'POST', body: JSON.stringify({ libraryIds: [libraryId] }) })).status, 204);
    const observer = await first.context.newPage();
    const empty = observer.getByText('Seu histórico de leitura está vazio.', { exact: true });
    const currentHistory = async () => (await ana('/api/me/reading-history')).body.entries;
    const mark = (chapterId, read) =>
      ana('/api/me/reading-progress/state', { method: 'PUT', body: JSON.stringify({ ...WORK, chapterId, read }) });

    observer.on('pageerror', (error) => errors.push(error.message));
    await observer.goto(`${base}/history`);
    await empty.waitFor();
    assert.equal((await mark('chapter-2', true)).status, 200);
    assert.equal(
      (
        await ana('/api/me/reading-progress/state/previous', {
          method: 'PUT',
          body: JSON.stringify({ ...WORK, chapterId: 'chapter-3' }),
        })
      ).status,
      204,
    );
    assert.deepEqual(await currentHistory(), []);
    assert.equal((await mark('chapter-1', false)).status, 200);

    const readSecondPage = async () => {
      await first.page.goto(`${base}${chapterPath(1)}`);
      await loadedScreen(first.page);
      await first.page.keyboard.press('ArrowLeft');
      await loadedScreen(first.page);
      await observer.getByText('Na página 2', { exact: true }).waitFor();
    };

    await readSecondPage();
    const [read] = await currentHistory();

    assert.equal(read.chapterId, 'chapter-1');
    assert.match(await observer.locator('.chapters-actions time').first().innerText(), /\d{1,2}:\d{2}/);
    assert.equal(await observer.locator('.chapters-chapter').first().innerText(), 'Capítulo 1');
    const card = observer.locator('.chapters-day li').first();
    const heading = observer.locator('app-history-page .page-heading');
    const desktopCard = await card.boundingBox();
    const desktopHeading = await heading.boundingBox();

    assert.ok(Math.abs(desktopCard.width - desktopHeading.width) <= 2, 'desktop rows use the same width as the page heading');
    await observer.screenshot({ path: path.join(artifacts, 'history-desktop.png') });
    await observer.setViewportSize({ width: 390, height: 844 });
    const mobileCard = await card.boundingBox();
    const mobileDetails = await card.locator('.chapters-entry').boundingBox();
    const mobileActions = await card.locator('.chapters-actions').boundingBox();

    assert.ok(Math.abs(mobileCard.width - mobileDetails.width) <= 2, 'mobile details use the full card width');
    assert.ok(mobileActions.y >= mobileDetails.y + mobileDetails.height - 1, 'mobile actions sit below the details');
    await observer.screenshot({ path: path.join(artifacts, 'history-mobile.png') });
    assert.equal((await mark('chapter-1', false)).status, 200);
    await observer.getByText('Não lido', { exact: true }).waitFor();
    const unread = await chapterState(1);

    assert.equal((await currentHistory())[0].readAt, read.readAt);
    await observer.getByRole('button', { name: /Remover .* do histórico/ }).click();
    const removal = observer.getByRole('alertdialog', { name: 'Remover do histórico' });

    await removal.getByRole('button', { name: 'Cancelar', exact: true }).click();
    assert.equal((await currentHistory()).length, 1);
    await observer.getByRole('button', { name: /Remover .* do histórico/ }).click();
    await removal.getByRole('button', { name: 'Remover do histórico', exact: true }).click();
    await empty.waitFor();
    assert.deepEqual(await chapterState(1), unread);

    await readSecondPage();
    const partial = await chapterState(1);

    await observer.getByRole('button', { name: 'Limpar histórico', exact: true }).click();
    await observer
      .getByRole('alertdialog', { name: 'Limpar histórico' })
      .getByRole('button', { name: 'Limpar histórico', exact: true })
      .click();
    await empty.waitFor();
    assert.deepEqual(await chapterState(1), partial);
    assert.deepEqual(errors, []);
    assert.deepEqual(cspViolations, [], 'content security policy violations');
    console.log('Reading history UI: passed');
  } else if (statusOnly) {
    const first = await open('ana', 'pt-BR');
    const curator = await open('bia', 'pt-BR');
    const bia = caller(await signIn('/auth/login', 'bia', 'bia-password'));
    const libraryId = await saveWork(bia);

    for (const account of [ana, bia]) {
      const added = await account('/api/me/library/entries', { method: 'POST', body: JSON.stringify({ libraryIds: [libraryId] }) });

      assert.equal(added.status, 204);
    }

    const libraryCard = curator.page.getByRole('article', { name: 'Wire round trip' });
    // Filter the same work in the catalog, details, personal library and download history.
    const chooseStatus = async (page, status) => {
      const selector = page.locator('app-chapter-status-filter').first().getByRole('combobox', { name: 'Status', exact: true });

      await selector.focus();
      await selector.press('ArrowDown');
      const options = page.getByRole('listbox').getByRole('option');

      await options.last().waitFor();
      assert.deepEqual(
        (await options.allTextContents()).map((text) => text.trim()),
        ['Não lido', 'Baixado', 'Iniciados', 'Concluído'],
      );

      for (const name of status) await options.getByText(name, { exact: true }).click();

      await selector.press('Escape');
    };
    const mark = (account, number, read) =>
      account('/api/me/reading-progress/state', { method: 'PUT', body: JSON.stringify({ ...WORK, chapterId: `chapter-${number}`, read }) });

    assert.equal((await mark(bia, 1, false)).status, 200);

    assert.equal((await mark(ana, 2, true)).status, 200);
    assert.equal(
      (
        await bia('/api/me/reading-progress/position', {
          method: 'PUT',
          body: JSON.stringify({
            ...WORK,
            chapterId: 'chapter-1',
            sourcePage: 2,
            part: 1,
            imageIndex: 2,
            baseRevision: (await chapterState(1, bia))?.revision ?? 0,
          }),
        })
      ).status,
      200,
    );

    await curator.page.goto(`${base}/sources/search`);
    const searches = [];

    curator.page.on('request', (request) => {
      if (/\/api\/catalog\/[^/]+\/search$/.test(request.url())) searches.push(request.url());
    });
    await curator.page.getByLabel('Buscar mangá').fill('Wire');
    await curator.page.getByRole('button', { name: 'Buscar', exact: true }).click();
    const wire = curator.page
      .getByRole('region', { name: 'Resultados de Kotlin consumer fixture' })
      .getByRole('link', { name: /Wire round trip/ });

    await wire.waitFor();
    const searchCount = searches.length;

    await chooseStatus(curator.page, ['Iniciados']);
    await wire.click();
    await curator.page.locator('.manga-details h2').first().waitFor();
    await chooseStatus(curator.page, ['Concluído', 'Iniciados']);
    await until(
      () => curator.page.locator('.chapter-row').count(),
      (count) => count === 1,
      'Bia sees her chapter in progress',
    );
    await curator.page.getByRole('button', { name: 'Voltar aos resultados', exact: true }).click();
    await wire.waitFor();
    assert.match(await curator.page.locator('app-chapter-status-filter').first().innerText(), /Iniciados/);
    assert.equal(searches.length, searchCount);

    await first.page.goto(`${base}/my-library`);
    await chooseStatus(first.page, ['Concluído']);
    await first.page.getByRole('article', { name: 'Wire round trip' }).waitFor();
    await curator.page.goto(`${base}/my-library`);
    await libraryCard.waitFor();
    await chooseStatus(curator.page, ['Concluído']);
    await libraryCard.waitFor({ state: 'hidden' });
    // Clearing from the panel footer lifts only the status restriction.
    const curatorSelector = curator.page
      .locator('app-chapter-status-filter')
      .first()
      .getByRole('combobox', { name: 'Status', exact: true });

    await curatorSelector.focus();
    await curatorSelector.press('ArrowDown');
    await curator.page.getByRole('button', { name: 'Limpar seleção de status' }).click();
    await curatorSelector.press('Escape');
    await libraryCard.waitFor();
    await chooseStatus(curator.page, ['Não lido', 'Iniciados']);
    await libraryCard.getByRole('link', { name: /Wire round trip/ }).click();
    await curator.page.locator('.manga-details h2').first().waitFor();
    await curator.page.locator('.chapter-row').first().waitFor();
    await chooseStatus(curator.page, ['Iniciados']);
    await until(
      () => curator.page.locator('.chapter-row').count(),
      (count) => count === 1,
      'Bia sees her chapter in progress',
    );
    assert.equal((await mark(bia, 1, true)).status, 200);
    await curator.page.getByText('Nenhum resultado corresponde ao status selecionado.').waitFor();

    const admission = await bia('/api/downloads', {
      method: 'POST',
      body: JSON.stringify({ ...WORK, chapterIds: ['chapter-1'] }),
    });

    assert.equal(admission.status, 200);
    await until(
      async () => (await bia('/api/downloads/history?statuses=downloaded')).body.total,
      (total) => total === 1,
      'a real local copy matches the history filter',
      60_000,
    );
    await curator.page.goto(`${base}/downloads`);
    await chooseStatus(curator.page, ['Baixado']);
    // The fixture names its chapters by number, so the row is found by its chapter-1 output.
    const downloadedJob = curator.page.locator('.job-row').filter({ hasText: /\/chapter-1-[^/]+\.cbz/ });

    await downloadedJob.waitFor();
    await until(
      () => curator.page.locator('.job-row').count(),
      (count) => count === 1,
      'only the downloaded job matches',
    );
    await curator.page.goto(`${base}/my-library`);
    // This visit restores the last library selection, so isolate the downloaded status first.
    await curatorSelector.focus();
    await curatorSelector.press('ArrowDown');
    await curator.page.getByRole('button', { name: 'Limpar seleção de status' }).click();
    await curatorSelector.press('Escape');
    await chooseStatus(curator.page, ['Baixado']);
    await libraryCard.waitFor();
    assert.equal((await admin(`/api/storage/chapters/${admission.body[0].id}/delete`, { method: 'POST', body: '{}' })).status, 200);
    await libraryCard.waitFor({ state: 'hidden' });
    await curator.page.goto(`${base}/downloads`);
    await chooseStatus(curator.page, ['Baixado']);
    await curator.page.getByText('Nenhum resultado corresponde ao status selecionado.').waitFor();

    assert.deepEqual(errors, []);
    assert.deepEqual(cspViolations, [], 'content security policy violations');
    console.log('Chapter status filter UI: passed');
  } else {
    // A reader starts the work from the action before the list, using only the keyboard.
    const first = await open('ana', 'pt-BR');

    const libraryId = await saveWork();

    await openWork(first.page, libraryId);
    const start = first.page.getByRole('link', { name: 'Começar leitura - Capítulo 1', exact: true });

    await start.waitFor();
    assert.ok(
      await first.page.evaluate(() => {
        const action = document.querySelector('.reading-next');
        const list = document.querySelector('.chapter-list');

        return !!action && !!list && !!(action.compareDocumentPosition(list) & 4);
      }),
      'the reading action comes before the chapter list',
    );
    await start.focus();
    await first.page.keyboard.press('Enter');
    await first.page.waitForURL((url) => url.pathname === chapterPath(1));
    await loadedScreen(first.page);
    await delay(250);
    assert.equal(await chapterState(1), undefined, 'opening a chapter on its first page leaves it unread');
    // Japanese direction: the left arrow goes forward. Reading starts on page 2.
    await first.page.keyboard.press('ArrowLeft');
    await loadedScreen(first.page);
    await until(
      () => chapterState(1),
      (value) => value?.state === 'reading' && value.position?.sourcePage === 1,
      'the second page starts reading progress',
    );
    await first.page.keyboard.press('ArrowLeft');
    await first.page.getByRole('img', { name: 'Imagem 3 de 4', exact: true }).waitFor();
    await loadedScreen(first.page);
    const partial = await until(
      () => chapterState(1),
      (value) => value?.state === 'reading' && value.position?.sourcePage === 2,
      'the displayed position is saved',
    );

    assert.equal(partial.position.imageIndex, 2);
    // Opening the work, preloading the next images and the partial reading never complete it.
    assert.notEqual((await chapterState(1)).state, 'read');

    // The same user resumes in another browser, in English, after a full reload of the application.
    const second = await open('ana', 'en-US');

    await second.page.goto(`${base}${chapterPath(1)}`);
    await second.page.getByRole('img', { name: 'Image 3 of 4', exact: true }).waitFor();
    await second.page.waitForURL((url) => url.searchParams.get('image') === '3');
    // An explicit position in the address wins over the saved one.
    await second.page.goto(`${base}${chapterPath(1)}?image=1`);
    await second.page.getByRole('img', { name: 'Image 1 of 4', exact: true }).waitFor();
    await second.page.goto(`${base}${chapterPath(1)}?image=3`);
    await loadedScreen(second.page);
    await second.page.keyboard.press('ArrowLeft');
    await second.page.getByRole('img', { name: 'Image 4 of 4', exact: true }).waitFor();
    await loadedScreen(second.page);
    await until(
      () => chapterState(1),
      (value) => value?.state === 'read',
      'displaying the last screen completes the chapter',
    );
    await second.page.screenshot({ path: path.join(artifacts, 'reader-completed-en.png') });

    // The details show chapter 1 read, with less emphasis and a label, and continue with chapter 2.
    await openWork(first.page, libraryId);
    await first.page.getByRole('link', { name: 'Continuar leitura - Capítulo 2', exact: true }).waitFor();
    const readRow = first.page.locator('.chapter-row.read');

    assert.equal(await readRow.count(), 1);
    await readRow.getByText('Lido', { exact: true }).waitFor();
    await first.page.getByRole('button', { name: 'Marcar 1 como não lido', exact: true }).waitFor();
    await first.page.screenshot({ path: path.join(artifacts, 'details-continue-pt.png'), fullPage: true });

    // A failed image never completes a chapter, even after reaching its last screen.
    await first.page.route('**/api/reader/readings/*/images/3', (route) =>
      route.fulfill({ status: 502, contentType: 'application/json', body: '{"code":"INVALID_IMAGE"}' }),
    );
    await first.page.getByRole('link', { name: 'Continuar leitura - Capítulo 2', exact: true }).click();
    await first.page.waitForURL((url) => url.pathname === chapterPath(2));
    await loadedScreen(first.page);

    for (let turn = 0; turn < 3; turn++) {
      await first.page.keyboard.press('ArrowLeft');
      await delay(400);
    }

    try {
      await first.page.locator('.image-error[role="alert"]').waitFor({ state: 'attached', timeout: 10_000 });
    } catch (error) {
      await first.page.screenshot({ path: path.join(artifacts, 'failure-image-error.png'), fullPage: true });
      console.error(
        await first.page.evaluate(() => [document.location.href, document.querySelector('app-reader-page')?.innerHTML.slice(0, 3000)]),
      );

      throw error;
    }

    await until(
      () => chapterState(2),
      (value) => value?.state === 'reading' && value.position?.sourcePage === 2,
      'the last loaded screen is saved',
    );
    await delay(2500);
    assert.equal((await chapterState(2)).state, 'reading', 'a failed last image does not complete the chapter');
    await first.page.unroute('**/api/reader/readings/*/images/3');

    // A late save, sent before a manual mark and answered after a chapter change, changes nothing.
    let release;
    const held = new Promise((resolve) => {
      release = resolve;
    });
    let heldSaves = 0;

    await first.page.route('**/api/me/reading-progress/position', async (route) => {
      heldSaves++;
      await held;
      await route.continue().catch(() => undefined);
    });
    await first.page.goto(`${base}${chapterPath(3)}`);
    await loadedScreen(first.page);
    await first.page.keyboard.press('ArrowLeft');
    await loadedScreen(first.page);
    await until(
      async () => heldSaves,
      (count) => count === 1,
      'the position save is sent',
    );
    assert.equal(
      (
        await ana('/api/me/reading-progress/state', {
          method: 'PUT',
          body: JSON.stringify({ ...WORK, chapterId: 'chapter-3', read: true }),
        })
      ).status,
      200,
    );
    // An in-app chapter change: the held save belongs to the previous visit.
    await first.page.mouse.move(640, 4);
    await first.page.getByRole('button', { name: 'Capítulo anterior', exact: true }).click();
    await first.page.waitForURL((url) => url.pathname === chapterPath(2));
    await loadedScreen(first.page);
    release();
    await delay(800);
    await first.page.unroute('**/api/me/reading-progress/position');
    assert.equal((await chapterState(3)).state, 'read', 'the late save lost against the manual mark');
    // The new visit resumed chapter 2 at image 3 and still saves its own chapter.
    await first.page.getByRole('img', { name: 'Imagem 3 de 4', exact: true }).waitFor();
    await first.page.keyboard.press('ArrowRight');
    await loadedScreen(first.page);
    await until(
      () => chapterState(2),
      (value) => value?.position?.sourcePage === 1,
      'the new visit saves its position',
    );

    // The menu clears a completed or partial chapter, and everything read is up to date.
    await openWork(first.page, libraryId);

    for (const number of [1, 2]) {
      await first.page.getByRole('button', { name: `Mais ações para ${number}`, exact: true }).click();
      await first.page
        .getByRole('menu', { name: `Mais ações para ${number}`, exact: true })
        .getByRole('menuitem', { name: 'Limpar progresso', exact: true })
        .click();
      await until(
        () => chapterState(number),
        (value) => value?.state === 'unread' && value.position === null,
        `chapter ${number} is unread again with no saved position`,
      );
    }

    await first.page.locator('.chapter-row.read').first().waitFor();
    assert.equal(await first.page.locator('.chapter-row.read').count(), 1, 'only chapter 3 stays read');

    for (const number of [1, 2]) {
      await first.page.getByRole('button', { name: `Marcar ${number} como lido`, exact: true }).click();
      await first.page.getByRole('button', { name: `Marcar ${number} como não lido`, exact: true }).waitFor();
    }

    await first.page.getByText('Leitura em dia', { exact: true }).waitFor();
    assert.equal(await first.page.locator('.reading-next a').count(), 0, 'no action points at a chapter when everything is read');

    // Another user, a curator, sees none of it and starts the work from the beginning.
    const curator = await open('bia', 'pt-BR');

    // Every details response carries readingOrder; there is no client-side fallback order.
    await openWork(curator.page, libraryId);
    const curatorStart = curator.page.getByRole('link', { name: 'Começar leitura - Capítulo 1', exact: true });
    const downloadMenu = curator.page.getByRole('button', { name: 'Fazer download', exact: true });
    let fixtureCursor = Date.now();
    const showDownload = (chapter, status, completedPages = 0, sourcePageCount = 0) =>
      curator.page.evaluate(
        ({ job, cursor }) =>
          document.dispatchEvent(
            new globalThis.CustomEvent('fixture-download-snapshot', {
              detail: { cursor, jobs: [job], sessions: [], interventions: [] },
            }),
          ),
        {
          job: { ...WORK, id: 'fixture-download', chapterId: `chapter-${chapter}`, status, completedPages, sourcePageCount },
          cursor: fixtureCursor++,
        },
      );
    const nextProgress = curator.page.locator('.reading-next').getByRole('progressbar');

    // The next chapter starts from the work's header, under its title; the chapter toolbar keeps the
    // heading and date on the left and the list actions on the right, centred on the same row.
    const workTitle = curator.page.locator('.manga-details .work-title h2');
    const heading = curator.page.locator('.chapter-toolbar h3');
    const date = curator.page.locator('.chapter-toolbar h3 + div');
    const [desktopWorkTitle, desktopHeading, desktopDate, desktopReading, desktopDownload] = await Promise.all(
      [workTitle, heading, date, curatorStart, downloadMenu].map((element) => element.boundingBox()),
    );

    assert.ok(desktopWorkTitle && desktopHeading && desktopDate && desktopReading && desktopDownload);
    assert.ok(desktopDate.y - (desktopHeading.y + desktopHeading.height) <= 4, 'the date sits close below the heading');
    assert.ok(desktopWorkTitle.y + desktopWorkTitle.height <= desktopReading.y, 'the reading action sits below the work title');
    assert.ok(desktopReading.y + desktopReading.height < desktopHeading.y, 'the reading action comes before the chapter list');
    const desktopTitleCenter = (desktopHeading.y + desktopDate.y + desktopDate.height) / 2;

    assert.ok(Math.abs(desktopTitleCenter - (desktopDownload.y + desktopDownload.height / 2)) < 2, 'the list actions share the title row');
    assert.ok(desktopHeading.x + desktopHeading.width < desktopDownload.x);
    await curator.page.setViewportSize({ width: 390, height: 844 });
    const [mobileReading, mobileHeading, mobileDate, mobileDownload] = await Promise.all(
      [curatorStart, heading, date, downloadMenu].map((element) => element.boundingBox()),
    );

    assert.ok(mobileReading && mobileHeading && mobileDate && mobileDownload);
    assert.ok(mobileReading.y + mobileReading.height < mobileHeading.y, 'the reading action stays before the chapter list');
    assert.ok(mobileDate.y + mobileDate.height < mobileDownload.y, 'the list actions wrap below the title');
    await curator.page.setViewportSize({ width: 1280, height: 900 });
    assert.equal(await curator.page.locator('.chapter-row.read').count(), 0);
    assert.equal(await curator.page.locator('.chapter-list input[type=checkbox]').count(), 0);
    const chapterThree = curator.page.locator('.chapter-row').first();

    assert.equal(await chapterThree.locator('.chapter-meta span').textContent(), 'Capítulo 3');
    assert.equal(await chapterThree.locator('.chapter-meta time').textContent(), '23/11/2026');

    await showDownload(2, 'DOWNLOADING', 1, 4);
    assert.equal(await curatorStart.isEnabled(), true);
    assert.equal(await nextProgress.count(), 0);
    await showDownload(1, 'QUEUED');
    const disabledStart = curator.page.getByRole('button', { name: 'Começar leitura - Capítulo 1', exact: true });

    await disabledStart.waitFor();
    assert.equal(await disabledStart.isDisabled(), true);
    assert.equal(await nextProgress.getAttribute('aria-valuenow'), null);
    await showDownload(1, 'DOWNLOADING', 1, 4);
    await until(
      () => nextProgress.getAttribute('aria-valuenow'),
      (value) => value === '25',
      'the button follows download progress',
    );
    await showDownload(1, 'PROCESSING', 4, 4);
    await until(
      () => nextProgress.getAttribute('aria-valuenow'),
      (value) => value === '100',
      'the button stays disabled during processing',
    );
    assert.equal(await disabledStart.isDisabled(), true);
    await showDownload(1, 'COMPLETED', 4, 4);
    await curatorStart.waitFor();
    assert.equal(await nextProgress.count(), 0);
    await showDownload(1, 'CANCELLED');

    const requested = [];

    await curator.page.route('**/api/downloads', (route) => {
      if (route.request().method() !== 'POST') {
        return route.continue();
      }

      requested.push(route.request().postDataJSON().chapterIds);

      return route.fulfill({ status: 502, json: { code: 'RUNTIME_UNAVAILABLE' } });
    });
    const chooseDownload = async (name) => {
      await downloadMenu.click();
      await curator.page.getByRole('menuitem', { name, exact: true }).click();
      await curator.page.getByRole('alert').filter({ hasText: 'As fontes estão indisponíveis no momento.' }).waitFor();
    };

    await downloadMenu.click();
    const downloadPopup = curator.page.getByRole('menu', { name: 'Fazer download' });
    const downloadItems = downloadPopup.getByRole('menuitem');

    await downloadItems.first().waitFor();
    const downloadLabels = await downloadItems.allTextContents();

    assert.deepEqual(
      downloadLabels.map((label) => label.trim()),
      ['Próximo capítulo', 'Próximos 5 capítulos', 'Próximos 10 capítulos', 'Próximos 25 capítulos', 'Não lidos', 'Todos'],
    );
    await downloadPopup.press('Escape');
    await downloadPopup.waitFor({ state: 'hidden' });
    await chooseDownload('Próximo capítulo');
    await chooseDownload('Próximos 5 capítulos');
    await chapterThree.getByRole('button', { name: 'Mais ações para 3', exact: true }).click();
    const external = curator.page.getByRole('menuitem', { name: 'Abrir no site externo', exact: true }).locator('a');

    assert.equal(await external.getAttribute('href'), 'https://fixture.invalid/3');
    assert.equal(await external.getAttribute('target'), '_blank');
    await curator.page.getByRole('menuitem', { name: 'Marcar anteriores como lidos', exact: true }).click();
    const curatorContinue = curator.page.getByRole('link', { name: 'Continuar leitura - Capítulo 3', exact: true });

    await curatorContinue.waitFor();
    await showDownload(3, 'DOWNLOADING', 3, 4);
    const disabledContinue = curator.page.getByRole('button', { name: 'Continuar leitura - Capítulo 3', exact: true });

    await disabledContinue.waitFor();
    assert.equal(await disabledContinue.isDisabled(), true);
    assert.equal(await nextProgress.getAttribute('aria-valuenow'), '75');
    await showDownload(3, 'FAILED', 3, 4);
    await curatorContinue.waitFor();
    assert.equal(await nextProgress.count(), 0);
    assert.equal(await curator.page.locator('.chapter-row.read').count(), 2);
    assert.equal(await chapterThree.getByRole('button', { name: 'Marcar 3 como lido', exact: true }).count(), 1);
    await chooseDownload('Não lidos');
    assert.deepEqual(requested, [['chapter-1'], ['chapter-1', 'chapter-2', 'chapter-3'], ['chapter-3']]);
    await chapterThree.getByRole('button', { name: 'Marcar 3 como lido', exact: true }).click();
    await curator.page.getByText('Leitura em dia', { exact: true }).waitFor();
    const downloadedPattern = '**/api/downloaded-chapters?*';
    let downloadedNumbers = [1];

    await curator.page.route(downloadedPattern, (route) =>
      route.fulfill({
        json: downloadedNumbers.map((number) => ({
          downloadId: `download-${number}`,
          listedChapterId: `chapter-${number}`,
          previousVersion: false,
        })),
      }),
    );
    const openWithDownloads = async () => {
      const loaded = curator.page.waitForResponse((response) => new URL(response.url()).pathname === '/api/downloaded-chapters');

      await openWork(curator.page, libraryId);
      await loaded;
    };

    await openWithDownloads();
    await curator.page.getByText('Leitura em dia', { exact: true }).waitFor();
    await showDownload(2, 'QUEUED');
    await downloadMenu.click();
    assert.equal(await downloadPopup.getByRole('menuitem', { name: 'Não lidos', exact: true }).isDisabled(), true);
    assert.equal(await downloadPopup.getByRole('menuitem', { name: 'Próximo capítulo', exact: true }).isDisabled(), true);
    await downloadPopup.getByRole('menuitem', { name: 'Todos', exact: true }).click();
    await until(
      async () => requested.at(-1),
      (chapters) => chapters?.join(',') === 'chapter-3',
      'all downloads the missing read chapter without adding downloaded or queued chapters',
    );
    assert.equal(requested.length, 4);

    downloadedNumbers = [1, 2];
    await openWithDownloads();
    await showDownload(3, 'QUEUED');
    await downloadMenu.click();
    assert.equal(await downloadPopup.getByRole('menuitem', { name: 'Todos', exact: true }).isDisabled(), true);

    downloadedNumbers = [1, 2, 3];
    await openWithDownloads();
    await until(() => downloadMenu.isDisabled(), Boolean, 'the download menu is disabled once every chapter is downloaded');
    await curator.page.unroute(downloadedPattern);
    await curator.page.unroute('**/api/downloads');
    const serverLibrary = caller(await signIn('/auth/login', 'bia', 'bia-password'));

    for (const account of [ana, serverLibrary]) {
      const added = await account('/api/me/library/entries', { method: 'POST', body: JSON.stringify({ libraryIds: [libraryId] }) });

      assert.equal(added.status, 204);
    }

    const bia = caller(await signIn('/auth/login', 'bia', 'bia-password'));

    for (const number of [1, 2, 3]) {
      const mark = await bia('/api/me/reading-progress/state', {
        method: 'PUT',
        body: JSON.stringify({ ...WORK, chapterId: `chapter-${number}`, read: false }),
      });

      assert.equal(mark.status, 200);
    }

    // The card opens the correct reader directly and resumes the saved image on return.
    await curator.page.goto(`${base}/my-library`);
    const libraryCard = curator.page.getByRole('article', { name: 'Wire round trip' });

    await libraryCard.getByRole('link', { name: 'Começar leitura', exact: true }).click();
    await curator.page.waitForURL((url) => url.pathname === chapterPath(1));
    await loadedScreen(curator.page);
    await curator.page.keyboard.press('ArrowLeft');
    await until(
      () => chapterState(1, bia),
      (value) => value?.position?.sourcePage === 1,
      'the reading shortcut leaves the correct position to resume',
    );
    await curator.page.goto(`${base}/my-library`);
    await libraryCard.getByRole('link', { name: 'Continuar lendo', exact: true }).click();
    await curator.page.waitForURL((url) => url.pathname === chapterPath(1));
    await curator.page.getByRole('img', { name: 'Imagem 2 de 4', exact: true }).waitFor();
    // Leaving the reader tells the server, which runs the automatic removals the reading left pending.
    const readerClosed = curator.page.waitForRequest(
      (request) => request.method() === 'POST' && new URL(request.url()).pathname === '/api/reader/close',
    );

    // An in-app navigation (back to the library) destroys the reader, which posts the notice.
    await curator.page.goBack();
    await curator.page.waitForURL((url) => url.pathname === '/my-library');
    await readerClosed;

    const finishedShortcut = first.page.waitForResponse((response) => response.url().endsWith('/api/me/reading-progress/library'));

    await first.page.goto(`${base}/my-library`);
    const finishedCard = first.page.getByRole('article', { name: 'Wire round trip' });

    assert.equal((await finishedShortcut).status(), 200);
    await finishedCard.waitFor();
    assert.equal(await finishedCard.locator('a[href^="/read/"]').count(), 0);
    await finishedCard.getByRole('link', { name: /Wire round trip/ }).click();
    await first.page.getByText('Leitura em dia', { exact: true }).waitFor();

    // Vertical mode completes at the real end of the strip.
    assert.equal(
      (
        await ana('/api/me/reader-preferences', {
          method: 'PUT',
          body: JSON.stringify({ mode: 'vertical', direction: 'rtl', doublePage: false, doublePageStart: 1, fit: 'width' }),
        })
      ).status,
      200,
    );
    assert.equal(
      (
        await ana('/api/me/reading-progress/state', {
          method: 'PUT',
          body: JSON.stringify({ ...WORK, chapterId: 'chapter-2', read: false }),
        })
      ).status,
      200,
    );
    const completions = [];

    second.page.on('response', (response) => {
      if (response.url().includes('/api/me/reading-progress/')) {
        completions.push(`${response.request().method()} ${new URL(response.url()).pathname} ${response.status()}`);
      }
    });
    await second.page.goto(`${base}${chapterPath(2)}`);
    await second.page.waitForFunction(() => document.querySelectorAll('app-vertical-viewer figure').length === 4);
    await delay(1000);
    assert.equal((await chapterState(2)).state, 'unread', 'the first page of the strip leaves the chapter unread');
    await second.page
      .locator('app-vertical-viewer figure')
      .nth(1)
      .evaluate((figure) => figure.scrollIntoView({ block: 'start' }));
    await until(
      () => chapterState(2),
      (value) => value?.state === 'reading' && value.position?.sourcePage === 1,
      'scrolling to the second page starts reading progress',
    );

    for (let step = 0; step < 30 && (await chapterState(2)).state !== 'read'; step++) {
      await second.page.evaluate(() => {
        const strip = document.querySelector('app-vertical-viewer .strip');

        strip?.scrollBy({ top: strip.clientHeight * 3 });
      });
      await delay(300);
    }

    if ((await chapterState(2)).state !== 'read') {
      console.error(
        await second.page.evaluate(() => {
          const strip = document.querySelector('app-vertical-viewer .strip');
          const images = [...document.querySelectorAll('app-vertical-viewer img')].map((image) => [image.complete, image.naturalHeight]);

          return { top: strip?.scrollTop, client: strip?.clientHeight, height: strip?.scrollHeight, images };
        }),
        completions,
      );
    }

    assert.equal((await chapterState(2)).state, 'read', 'the end of the vertical strip completes the chapter');

    // English details: the same state in the other language, editorial names unchanged.
    await openWork(second.page, libraryId);
    assert.equal(
      await second.page.getByRole('link', { name: "Open manga on the source's website", exact: true }).getAttribute('href'),
      'https://fixture.invalid/manga',
    );
    await second.page.getByText('Reading up to date', { exact: true }).waitFor();
    await second.page.getByRole('button', { name: 'More actions for 1', exact: true }).click();
    await second.page.getByRole('menuitem', { name: 'Clear progress', exact: true }).click();
    await second.page.getByRole('link', { name: 'Continue reading - Chapter 1', exact: true }).waitFor();
    await second.page.screenshot({ path: path.join(artifacts, 'details-continue-en.png'), fullPage: true });
    const chapterOne = second.page.locator('.chapter-row').filter({ has: second.page.getByRole('link', { name: 'Read 1', exact: true }) });

    assert.equal(await second.page.getByRole('button', { name: 'Download', exact: true }).count(), 0);
    await chapterOne.click({ position: { x: 20, y: 2 } });
    await second.page.waitForURL((url) => url.pathname === chapterPath(1));

    // The chapter list starts with ten rows and offers all four page sizes.
    await writeFile(controlPath, JSON.stringify({ pageCount: 4, readerImages: true, chapterCount: 21 }));
    await curator.page.goto(`${base}/my-library`);
    await libraryCard.getByRole('link', { name: /Wire round trip/ }).click();
    await curator.page.getByRole('button', { name: 'Atualizar lista de capítulos', exact: true }).click();
    const pagination = curator.page.getByRole('navigation', { name: 'Paginação dos capítulos', exact: true });
    const rows = curator.page.locator('.chapter-row');

    await pagination.waitFor();
    assert.equal(await rows.count(), 10);
    await pagination.getByRole('combobox', { name: 'Itens por página', exact: true }).click();
    const sizeList = curator.page.getByRole('listbox');
    const pageSizes = sizeList.getByRole('option');

    await pageSizes.last().waitFor();
    assert.deepEqual(
      (await pageSizes.allTextContents()).map((text) => text.trim()),
      ['10', '20', '50', '100'],
    );
    await sizeList.getByRole('option', { name: '20', exact: true }).click();
    await until(
      () => rows.count(),
      (count) => count === 20,
      'choosing twenty changes the page size',
    );

    assert.deepEqual(errors, []);
    assert.deepEqual(cspViolations, [], 'content security policy violations');
    console.log('Reading progress UI: passed');
  }
} finally {
  await browser?.close();

  for (const child of children) {
    child.kill();
  }

  await delay(300);
  await rm(owned, { recursive: true, force: true }).catch(() => undefined);
}
