// Controlled fixture of the runner end-to-end smoke (scripts/runner-e2e-smoke.mjs). It never
// contacts a real site. One HTTP server on port 18100 (MANGA_E2E_FIXTURE_LISTEN overrides the
// address) serves:
//
// - /repo/index.json and /repo/<source>.tar.gz: a source repository with two controlled sources
//   (`e2e.alpha`, `e2e.beta`), built here in the package format the backend installs;
// - /site/<key>/...: the "site" those sources scrape: search, work details, page lists and PNG
//   images streamed slowly, a Cloudflare-like challenge (403 with `cf-mitigated: challenge`) that
//   the solver cookie unlocks, a browser verification that only a real browser passes, and a reader
//   (`check-*` chapters) whose own check a fake trawl or a person passes, and whose pages give the
//   address of the next one, each good for a single request;
// - POST /v1: a fake FlareSolverr that returns the unlocking cookie and a user agent, and fails
//   for the browser verification;
// - /sessions/...: a fake trawl, whose browser runs no page: it passes the check of `check-1`, fails
//   the one of `check-2` and finds the site making its visitors wait once on `check-3`;
// - /repos/e2e/runner/releases and /assets/<version>/<file>: a fake GitHub Releases API with the
//   runner releases found in `<data>/releases/<version>/` that /control has published;
// - /control: the smoke's control (published releases, browser verification acceptance) and
//   /control/stats with what the fixture saw.
//
//   node scripts/runner-e2e-fixture.mjs <data directory>
//
// It runs in the application container's network namespace (infra/compose.e2e.yaml), so every
// address above is loopback for the backend, the runner and the solver's Chromium. With a runner
// in another container (development `MANGA_RUNNER_COMMAND`), MANGA_E2E_SITE_ORIGIN names the
// address the sources use for the site.
import { createHash, randomBytes } from 'node:crypto';
import { existsSync, readFileSync } from 'node:fs';
import { createServer } from 'node:http';
import { join } from 'node:path';
import { crc32, deflateSync } from 'node:zlib';
import { sourceArchive } from './source-archive.mjs';

const data = process.argv[2] ?? '/fixture/data';
const port = 18100;
const origin = `http://127.0.0.1:${port}`;
/** Where the runner reaches the site; another address only when the runner is not in this network namespace. */
const siteOrigin = process.env.MANGA_E2E_SITE_ORIGIN ?? origin;
const sources = ['alpha', 'beta'];
/** Pages per chapter: `long-1` is the slow download, `read-1` the online reading, `human-1` needs a browser, `check-*` pass a check of the site. */
const chapters = { 'read-1': 4, 'long-1': 8, 'human-1': 2, 'plain-1': 2, 'check-1': 12, 'check-2': 12, 'check-3': 12 };
const TRAWL_USER_AGENT = 'Mozilla/5.0 (X11; Linux x86_64; rv:159.0) Gecko/20100101 Firefox/159.0';
/** Browser sessions of the fake trawl, each with the last chapter it opened and the cookies it was given. */
const trawlSessions = new Map();
const state = { releases: [], humanAccept: false, imageChunkDelayMs: 120 };
const stats = {
  requests: {},
  solver: [],
  challenged: [],
  images: [],
  active: {},
  humanAuthorized: 0,
  humanPageLoads: 0,
  trawl: [],
  limited: 0,
  reusedAddresses: 0,
};
/** The addresses of the pages of each `check-*` chapter already used since its check. */
const usedAddresses = new Map();

function png(width, height, seed) {
  const chunk = (type, body) => {
    const head = Buffer.alloc(8);

    head.writeUInt32BE(body.length, 0);
    head.write(type, 4, 'latin1');
    const crc = Buffer.alloc(4);

    crc.writeUInt32BE(crc32(Buffer.concat([Buffer.from(type, 'latin1'), body])) >>> 0, 0);

    return Buffer.concat([head, body, crc]);
  };
  const header = Buffer.alloc(13);

  header.writeUInt32BE(width, 0);
  header.writeUInt32BE(height, 4);
  header.set([8, 2, 0, 0, 0], 8);
  const rows = [];
  // Noise keeps the image large after compression, so streaming it takes several chunks.
  const noise = createHash('sha256').update(String(seed)).digest();

  for (let y = 0; y < height; y++) {
    rows.push(
      Buffer.from([0]),
      randomBytes(width * 3).map((value, index) => value ^ noise[index % noise.length]),
    );
  }

  return Buffer.concat([
    Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]),
    chunk('IHDR', header),
    chunk('IDAT', deflateSync(Buffer.concat(rows))),
    chunk('IEND', Buffer.alloc(0)),
  ]);
}

const image = png(480, 720, 1);

function manifest(key) {
  return {
    manifestVersion: 1,
    entrypoint: 'index.mjs',
    id: `e2e.${key}`,
    name: `E2E ${key}`,
    language: 'pt-BR',
    version: '1.0.0',
    capabilities: {
      popular: false,
      latestUpdates: false,
      filters: false,
      dynamicFilters: false,
      preferences: false,
      browserVerification: true,
      imageUrlResolution: false,
    },
  };
}

function sourceModule(key) {
  const site = `${siteOrigin}/site/${key}`;

  return `import { defineSource, readImageResponse, SourceError } from '@manga-happiness/extractor-sdk';
export const manifest = ${JSON.stringify(manifest(key))};
const site = ${JSON.stringify(site)};
const signalOf = (options) => (options?.signal ? { signal: options.signal } : {});
/** The reader asks for a check of its own: passed in one automatic browser, or by a person. */
const passReader = (context, chapter, options) => context.browser.resolve({
  url: site + '/reader/' + chapter.id,
  origin: new URL(site).origin,
  reason: 'E2E reader check',
  reference: { chapterId: chapter.id },
  timeoutMs: 120000,
  ...(options?.operationId ? { operationId: options.operationId } : {}),
  ...signalOf(options),
  async collect(page, signal) {
    await page.goto(site + '/reader/' + chapter.id, signal);
    while (!(await page.imageUrls()).length) await context.clock.sleep(500, signal);
    return { pages: ${chapters['check-1']}, by: 'person' };
  },
  automatic: {
    checks: ['turnstile'],
    async collect(page, signal) {
      await page.goto(site + '/reader/' + chapter.id, signal);
      const state = await page.evaluate('() => "reader-state"', undefined, signal);
      if (state.limitedFor) throw new SourceError('SOURCE_LIMITED', 'The site makes its visitors wait', { pausedUntil: context.clock.now() + state.limitedFor });
      if (!(await page.pass('turnstile', signal))) throw new SourceError('BROWSER_FAILED', 'The check did not pass');
      return page.evaluate('() => "reader-pages"', undefined, signal);
    },
  },
  validate: (value) => value.pages > 0,
});
export const createSource = defineSource(manifest, (context) => ({
  async getSearchManga(input, options) {
    const query = encodeURIComponent(input?.query ?? '');
    const response = await context.http.request({ url: site + '/search?q=' + query, ...signalOf(options) });
    const body = await response.json();
    return { page: input?.page ?? 1, hasNextPage: false, items: body.items.map((item) => ({ sourceId: manifest.id, id: item.id, title: item.title, url: site + '/manga/' + item.id, metadata: {} })) };
  },
  async getMangaUpdate(input, options) {
    const response = await context.http.request({ url: site + '/manga/' + encodeURIComponent(input.manga.id), ...signalOf(options) });
    const body = await response.json();
    return {
      manga: input.fetchDetails ? { ...input.manga, title: body.title } : input.manga,
      ...(input.fetchChapters ? { chapters: body.chapters.map((chapter) => ({ sourceId: manifest.id, id: chapter.id, mangaId: input.manga.id, name: chapter.name, number: chapter.number, url: site + '/chapters/' + chapter.id, metadata: {} })) } : {}),
    };
  },
  async getPageList(chapter, options) {
    if (chapter.id.startsWith('check-')) {
      const { pages } = await passReader(context, chapter, options);
      const { generation } = context.sessionScope;
      const chain = context.references.put({ next: 0, images: {} });
      return Array.from({ length: pages }, (_, index) => ({ sourceId: manifest.id, id: chapter.id + ':' + index, chapterId: chapter.id, index, url: site + '/images/' + chapter.id + '/' + index + '.png', metadata: { generation, chain } }));
    }
    const response = await context.http.request({ url: site + '/chapters/' + encodeURIComponent(chapter.id) + '/pages', ...signalOf(options) });
    const body = await response.json();
    return Array.from({ length: body.count }, (_, index) => ({ sourceId: manifest.id, id: chapter.id + ':' + index, chapterId: chapter.id, index, url: site + '/images/' + chapter.id + '/' + index + '.png', metadata: {} }));
  },
  async getImage(page, options) {
    // What the check authorized only works in the session as it was left.
    if (page.metadata.generation !== undefined && page.metadata.generation !== context.sessionScope.generation) throw new SourceError('STALE_SESSION', 'Authorized for another session');
    if (page.metadata.chain) {
      const chain = context.references.get(page.metadata.chain);
      while (!chain.images[page.index]) {
        const answer = await context.http.request({ url: site + '/addresses/' + page.chapterId + '/' + chain.next, ...signalOf(options) });
        if (!answer.ok) {
          await answer.body?.cancel();
          throw new SourceError('OPERATION_RESULT_EXPIRED', 'The address was used before', { status: answer.status });
        }
        const { image, next } = await answer.json();
        chain.images[chain.next] = image;
        chain.next = next;
        context.references.update(page.metadata.chain, chain);
      }
      return readImageResponse(await context.http.request({ url: site + chain.images[page.index], timeoutMs: 120000, ...signalOf(options) }), page.url);
    }
    return readImageResponse(await context.http.request({ url: page.url, timeoutMs: 120000, ...signalOf(options) }), page.url);
  },
}));
export const sources = { [manifest.id]: { manifest, createSource } };
`;
}

const packages = new Map(
  sources.map((key) => {
    const bytes = sourceArchive(
      new Map([
        ['index.mjs', Buffer.from(sourceModule(key))],
        ['sources.json', Buffer.from(JSON.stringify({ sources: [manifest(key)] }))],
      ]),
    );

    return [`e2e.${key}.tar.gz`, { manifest: manifest(key), bytes }];
  }),
);

function count(name) {
  stats.requests[name] = (stats.requests[name] ?? 0) + 1;
}

function json(response, value, status = 200) {
  response.writeHead(status, { 'content-type': 'application/json', 'cache-control': 'no-store' });
  response.end(JSON.stringify(value));
}

function cookies(request) {
  return Object.fromEntries(
    (request.headers.cookie ?? '')
      .split(';')
      .map((part) => part.trim().split('='))
      .filter(([name]) => name),
  );
}

function challenge(response, key) {
  response.writeHead(403, { 'cf-mitigated': 'challenge', 'content-type': 'text/html; charset=utf-8', 'cache-control': 'no-store' });
  response.end(`<!doctype html><html><title>Just a moment...</title><body><p>E2E challenge ${key}</p></body></html>`);
}

/**
 * A browser verification: a real browser loads it, waits for the smoke's acceptance and gets the cookie. The page keeps
 * Cloudflare's marker until then, because a person is only called while the browser shows a challenge.
 */
function browserVerification(response, key) {
  stats.humanPageLoads++;
  response.writeHead(403, { 'cf-mitigated': 'challenge', 'content-type': 'text/html; charset=utf-8', 'cache-control': 'no-store' });
  response.end(`<!doctype html><html lang="pt-BR"><title>Verificação E2E</title>
<body style="margin:0;background:#1f3b2c;color:#fff;font:32px sans-serif;display:grid;place-items:center;height:100vh">
<p id="state">Verificação controlada ${key}: aguardando</p>
<script>window._cf_chl_opt = { cType: 'managed' };</script>
<script>
const poll = async () => {
  const accepted = await fetch('/control/human').then((r) => r.json()).then((v) => v.accept).catch(() => false);
  if (!accepted) return setTimeout(poll, 500);
  await fetch('/site/${key}/human/authorize', { method: 'POST' });
  document.getElementById('state').textContent = 'Verificação aceita';
};
poll();
</script></body></html>`);
}

/** The reader of a `check-*` chapter in the browser of a person: its first image shows once the smoke accepts. */
function readerCheck(response, key, chapter) {
  stats.humanPageLoads++;
  response.writeHead(200, { 'content-type': 'text/html; charset=utf-8', 'cache-control': 'no-store' });
  response.end(`<!doctype html><html lang="pt-BR"><title>Leitor E2E</title><body><p>Confirme que você é uma pessoa</p>
<script>
const poll = async () => {
  const accepted = await fetch('/control/human').then((r) => r.json()).then((v) => v.accept).catch(() => false);
  if (!accepted) return setTimeout(poll, 500);
  await fetch('/site/${key}/reader/authorize', { method: 'POST' });
  const image = new Image();
  image.src = '/site/${key}/images/${chapter}/0.png';
  document.body.append(image);
};
poll();
</script></body></html>`);
}

/** Trawl's own API as far as the runner uses it. Its cookies let whoever has them load the images of `check-*`. */
async function trawl(request, response, path) {
  const body = await readBody(request);
  const [, id, action = ''] = /^\/sessions(?:\/([^/]+)(?:\/(.+))?)?$/.exec(path) ?? [];

  if (!id) {
    if (request.method === 'POST') trawlSessions.set(body.id, { chapter: '', cookies: [] });

    return json(response, request.method === 'POST' ? { id: body.id, busy: false, keepPage: true } : { sessions: [] }, 200);
  }

  if (!trawlSessions.has(id)) return json(response, { error: 'Session not found' }, 404);

  if (request.method === 'DELETE') {
    trawlSessions.delete(id);

    return json(response, { status: 'ok' });
  }

  const session = trawlSessions.get(id);
  const { chapter } = session;

  if (action === 'scrape') {
    session.chapter = String(body.url).split('/').at(-1);
    session.cookies.push(...(body.cookies ?? []));

    return json(response, { url: body.url, html: '<html></html>' });
  }

  if (action === 'eval') {
    const script = String(body.expression);

    if (script === 'navigator.userAgent') return json(response, { value: TRAWL_USER_AGENT });
    const limited = script.includes('reader-state') && chapter === 'check-3' && !stats.limited++;

    return json(response, {
      value: {
        text: JSON.stringify(
          script.includes('reader-state') ? (limited ? { limitedFor: 20000 } : {}) : { pages: chapters['check-1'], by: 'trawl' },
        ),
      },
    });
  }

  if (action === 'solveCaptchas') {
    stats.trawl.push({ chapter, at: Date.now() });
    usedAddresses.delete(chapter);

    return json(response, { attempted: ['turnstile'], solved: chapter === 'check-2' ? [] : ['turnstile'] });
  }

  const cookie = {
    name: 'e2e_reader',
    value: '1',
    domain: '127.0.0.1',
    path: '/',
    expires: -1,
    httpOnly: true,
    secure: false,
    sameSite: 'Lax',
  };

  return json(response, { cookies: [...session.cookies.filter(({ name }) => name !== cookie.name), cookie] });
}

async function streamImage(request, response, chapter, index) {
  const entry = { chapter, index, start: Date.now(), end: null, completed: false };

  stats.images.push(entry);
  stats.active[chapter] = (stats.active[chapter] ?? 0) + 1;
  let closed = false;

  response.once('close', () => {
    closed = true;
    entry.end ??= Date.now();
    stats.active[chapter]--;
  });
  response.writeHead(200, { 'content-type': 'image/png', 'content-length': image.length, 'cache-control': 'no-store' });
  const parts = 12;
  const size = Math.ceil(image.length / parts);
  const delay = chapter === 'long-1' ? state.imageChunkDelayMs * 2 : state.imageChunkDelayMs;

  for (let offset = 0; offset < image.length && !closed; offset += size) {
    if (offset + size >= image.length) {
      // The last bytes: the client may have the whole image before this function returns.
      entry.completed = true;
      entry.end = Date.now();
      response.end(image.subarray(offset));

      return;
    }

    response.write(image.subarray(offset, offset + size));
    await new Promise((resolve) => setTimeout(resolve, delay));
  }
}

async function site(request, response, url, key) {
  const path = url.pathname.slice(`/site/${key}`.length);
  const jar = cookies(request);

  count(`site:${key}:${path.split('/')[1] ?? ''}`);

  if (path === '/search') {
    const query = url.searchParams.get('q') ?? '';

    if (query.includes('challenge') && jar.e2e_solver !== '1') {
      stats.challenged.push({ key, cookies: Object.keys(jar), userAgent: request.headers['user-agent'] ?? null, at: Date.now() });

      return challenge(response, key);
    }

    return json(response, {
      items: [
        { id: `${key}-work`, title: `E2E ${key} ${query}`.trim() },
        { id: `${key}-other`, title: `E2E ${key} other` },
      ],
    });
  }

  if (path.startsWith('/manga/')) {
    return json(response, {
      title: `E2E ${key} work`,
      chapters: Object.keys(chapters).map((id, index) => ({ id, name: `Chapter ${index + 1} (${id})`, number: String(index + 1) })),
    });
  }

  const pages = /^\/chapters\/([a-z0-9-]+)\/pages$/.exec(path);

  if (pages && chapters[pages[1]]) {
    if (pages[1] === 'human-1' && jar.e2e_human !== '1') {
      return browserVerification(response, key);
    }

    return json(response, { count: chapters[pages[1]] });
  }

  if (path === '/human/authorize' && request.method === 'POST') {
    stats.humanAuthorized++;
    response.writeHead(200, { 'set-cookie': 'e2e_human=1; Path=/; SameSite=Lax', 'content-type': 'text/plain' });

    return response.end('ok');
  }

  const reader = /^\/reader\/(check-\d)$/.exec(path);

  if (reader) {
    return readerCheck(response, key, reader[1]);
  }

  const address = /^\/addresses\/(check-\d)\/(\d+)$/.exec(path);

  if (address) {
    const used = usedAddresses.get(address[1]) ?? new Set();
    const number = Number(address[2]);

    if (used.has(number)) {
      stats.reusedAddresses++;

      return json(response, { error: 'The address was used before' }, 404);
    }

    usedAddresses.set(address[1], used.add(number));

    return json(response, { image: `/images/${address[1]}/${number}.png`, next: number + 1 });
  }

  if (path === '/reader/authorize' && request.method === 'POST') {
    usedAddresses.clear();
    response.writeHead(200, { 'set-cookie': 'e2e_reader=1; Path=/; SameSite=Lax', 'content-type': 'text/plain' });

    return response.end('ok');
  }

  const picture = /^\/images\/([a-z0-9-]+)\/(\d+)\.png$/.exec(path);

  if (picture?.[1].startsWith('check-') && jar.e2e_reader !== '1') {
    return json(response, { error: 'The reader check comes first' }, 403);
  }

  if (picture && chapters[picture[1]]) {
    return streamImage(request, response, picture[1], Number(picture[2]));
  }

  response.writeHead(404).end();
}

async function readBody(request) {
  const parts = [];

  for await (const part of request) {
    parts.push(part);
  }

  return parts.length ? JSON.parse(Buffer.concat(parts).toString('utf8')) : {};
}

function releaseFiles(version) {
  const directory = join(data, 'releases', version);
  const manifestPath = join(directory, 'runner-release.json');

  if (!existsSync(manifestPath)) {
    return undefined;
  }

  const release = JSON.parse(readFileSync(manifestPath, 'utf8'));

  return { directory, release };
}

const server = createServer((request, response) => {
  void (async () => {
    const url = new URL(request.url, origin);

    if (url.pathname === '/repo/index.json') {
      count('repo:index');

      return json(response, {
        indexVersion: 1,
        name: 'E2E controlled repository',
        sources: [...packages].map(([file, { manifest: offer, bytes }]) => ({
          manifest: offer,
          package: {
            packageVersion: 1,
            url: `${origin}/repo/${file}`,
            bytes: bytes.length,
            sha256: createHash('sha256').update(bytes).digest('hex'),
          },
        })),
      });
    }

    if (url.pathname.startsWith('/repo/') && packages.has(url.pathname.slice(6))) {
      count('repo:archive');
      response.writeHead(200, { 'content-type': 'application/gzip' });

      return response.end(packages.get(url.pathname.slice(6)).bytes);
    }

    for (const key of sources) {
      if (url.pathname.startsWith(`/site/${key}/`)) {
        return site(request, response, url, key);
      }
    }

    if (url.pathname === '/sessions' || url.pathname.startsWith('/sessions/')) {
      return trawl(request, response, url.pathname);
    }

    if (url.pathname === '/v1' && request.method === 'POST') {
      const body = await readBody(request);

      stats.solver.push({ url: body.url, cmd: body.cmd, at: Date.now() });

      if (String(body.url).includes('/human-1/')) {
        return json(response, { status: 'error', message: 'Challenge not detected or not solved' });
      }

      return json(response, {
        status: 'ok',
        message: 'Challenge solved!',
        solution: {
          url: body.url,
          status: 200,
          // Sessions keep a `fixed` user agent by default, which refuses a solution with another one;
          // the fixture answers with the user agent the challenged request used.
          userAgent:
            stats.challenged.findLast((entry) => String(body.url).includes(`/site/${entry.key}/`))?.userAgent ??
            'Mozilla/5.0 (X11; Linux x86_64) E2E-FlareSolverr/1.0',
          cookies: [{ name: 'e2e_solver', value: '1', path: '/', httpOnly: false, secure: false }],
        },
      });
    }

    if (url.pathname === '/repos/e2e/runner/releases') {
      count('releases:list');

      return json(
        response,
        state.releases.flatMap((version) => {
          const files = releaseFiles(version);

          if (!files) {
            return [];
          }

          return [
            {
              tag_name: `runner-v${version}`,
              name: `Runner ${version}`,
              draft: false,
              prerelease: false,
              assets: ['runner-release.json', files.release.archive].map((name) => ({
                name,
                browser_download_url: `${origin}/assets/${version}/${name}`,
              })),
            },
          ];
        }),
      );
    }

    const asset = /^\/assets\/([0-9.]+)\/([A-Za-z0-9._-]+)$/.exec(url.pathname);

    if (asset) {
      const files = releaseFiles(asset[1]);

      if (!files || !['runner-release.json', files.release.archive].includes(asset[2])) {
        return response.writeHead(404).end();
      }

      count('releases:asset');
      response.writeHead(200, { 'content-type': 'application/octet-stream' });

      return response.end(readFileSync(join(files.directory, asset[2])));
    }

    if (url.pathname === '/control/human') {
      return json(response, { accept: state.humanAccept });
    }

    if (url.pathname === '/control/stats') {
      return json(response, { ...stats, trawlSessions: trawlSessions.size, state, now: Date.now() });
    }

    if (url.pathname === '/control' && request.method === 'POST') {
      Object.assign(state, await readBody(request));

      return json(response, state);
    }

    response.writeHead(404).end();
  })().catch(() => {
    if (!response.headersSent) {
      response.writeHead(500);
    }

    response.end();
  });
});

server.listen(port, process.env.MANGA_E2E_FIXTURE_LISTEN ?? '0.0.0.0', () => {
  console.log(JSON.stringify({ service: 'runner-e2e-fixture', origin, sources: [...packages.keys()] }));
});

for (const signal of ['SIGTERM', 'SIGINT']) {
  process.once(signal, () => {
    server.closeAllConnections();
    server.close(() => process.exit(0));
  });
}
