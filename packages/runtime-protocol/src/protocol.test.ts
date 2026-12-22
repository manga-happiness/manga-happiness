import { describe, expect, it } from 'vitest';
import {
  agreeLevel,
  CHUNK_MAX_BYTES,
  CONTRACT_LEVELS,
  definitions,
  messages,
  METHODS,
  parseCommand,
  parseOperation,
  REQUEST_KINDS,
  validate,
  validateMessage,
} from './index.js';

const manga = {
  sourceId: 'pt.toonlivre',
  id: '9007199254740993',
  url: 'https://toonlivre.net/title',
  title: 'Title',
  metadata: { upstreamId: '9007199254740993' },
};
const chapter = {
  sourceId: 'pt.toonlivre',
  id: 'chapter-1',
  mangaId: manga.id,
  url: manga.url + '/1',
  name: '1',
  metadata: { mangaId: manga.id, chapterId: 'chapter-1' },
};
const page = {
  sourceId: chapter.sourceId,
  id: 'chapter-1:0',
  url: chapter.url,
  chapterId: chapter.id,
  index: 0,
  metadata: { readerRef: 'opaque-private-reference' },
};
const command = {
  t: 'submit',
  operationId: 'op-1',
  sourceId: 'pt.toonlivre',
  sourceRevision: 'rev-1',
  method: 'getSearchManga',
  input: { page: 1, query: 'Title' },
  wait: 'interactive',
};
const operation = {
  operationId: 'op-1',
  sourceId: 'pt.toonlivre',
  sourceRevision: 'rev-1',
  method: 'getSearchManga',
  sessionId: 'session-1',
  generation: 1,
  revision: 1,
  state: 'RUNNING',
  startedAt: 0,
  updatedAt: 0,
  expiresAt: 300000,
};
const level = CONTRACT_LEVELS[0];

describe('runtime protocol v4', () => {
  it('validates every method input while preserving textual IDs and opaque references', () => {
    const inputs = {
      getSearchManga: command.input,
      getPopularManga: { page: 1 },
      getLatestUpdates: { page: 1 },
      getMangaUpdate: { manga, fetchDetails: true, fetchChapters: true },
      getPageList: { chapter },
      getImage: { page },
      getCover: { manga },
      getFilters: {},
      getPreferences: {},
      getChapterThumbnail: { chapter: { ...chapter, thumbnailUrl: 'https://example.test/thumbnails/1.webp' } },
      'upstream-identity': {
        mode: 'offline',
        direction: 'toLocal',
        works: [{ key: 'work-1', url: manga.url, chapters: [{ url: chapter.url, number: '1' }] }],
      },
    };

    for (const method of METHODS) {
      const value = { ...command, method, input: inputs[method] };

      expect(JSON.parse(JSON.stringify(parseCommand(value)))).toEqual(value);
    }
  });
  it('carries an optional HTTP(S) chapter comments URL', () => {
    const commented = { ...chapter, commentsUrl: 'https://example.test/comments/chapter-1' };

    expect(parseCommand({ ...command, method: 'getPageList', input: { chapter: commented } }).input).toEqual({ chapter: commented });

    for (const commentsUrl of ['/comments/chapter-1', 'javascript:alert(1)', '', 1]) {
      expect(() => parseCommand({ ...command, method: 'getPageList', input: { chapter: { ...chapter, commentsUrl } } })).toThrow();
    }
  });
  it.each([
    { method: 'unknown' },
    { input: { page: 0 } },
    { input: { page: 1, unexpected: true } },
    { sourceId: 1 },
    { operationId: '' },
    { timeoutMs: 300001 },
    { sourceRevision: undefined },
    { protocolVersion: 3 },
    { method: 'getImage', input: { page: { ...page, index: -1 } } },
    { method: 'getPageList', input: { chapter: { ...chapter, id: Number.MAX_SAFE_INTEGER + 1 } } },
  ])('rejects invalid command fields %j', (patch) => {
    expect(() => parseCommand({ ...command, ...patch })).toThrowError(expect.objectContaining({ code: 'INVALID_PAYLOAD' }));
  });
  it('rejects unsafe/cyclic/non-JSON input and excessive nesting without echoing private input', () => {
    const cycle: Record<string, unknown> = {};

    cycle.self = cycle;

    for (const value of [
      cycle,
      { ...command, input: { page: Number.NaN } },
      { ...command, input: { page: 1, filters: { at: new Date() } } },
    ]) {
      expect(() => parseCommand(value)).toThrow();
    }

    let nested: unknown = 'private-secret';

    for (let i = 0; i < 40; i++) {
      nested = { nested };
    }

    expect(() => parseCommand({ ...command, input: nested })).toThrowError(expect.not.objectContaining({ message: /private-secret/ }));
  });
  it('requires a wait class on every command', () => {
    expect(parseCommand(command).wait).toBe('interactive');
    expect(parseCommand({ ...command, wait: 'background' }).wait).toBe('background');
    expect(() => parseCommand({ ...command, wait: 'eventually' })).toThrowError(expect.objectContaining({ code: 'INVALID_PAYLOAD' }));
  });
  it('validates frame headers by type and refuses undeclared types and properties', () => {
    expect(validateMessage(level, 'runner', 'down', command).t).toBe('submit');
    expect(validateMessage(level, 'runner', 'up', { t: 'heartbeat', at: 1 }).t).toBe('heartbeat');
    expect(() => validateMessage(level, 'runner', 'up', { t: 'heartbeat', at: 1, cookies: 'x' })).toThrowError(
      expect.objectContaining({ code: 'INVALID_PAYLOAD' }),
    );

    for (const value of [{ t: 'snapshot' }, { t: 'toString' }, { t: 1 }, {}, [], null, 'hello']) {
      expect(() => validateMessage(level, 'runner', 'up', value)).toThrowError(expect.objectContaining({ code: 'UNKNOWN_MESSAGE' }));
    }

    // A type declared in one direction is unknown in the other.
    expect(() => validateMessage(level, 'runner', 'up', command)).toThrowError(expect.objectContaining({ code: 'UNKNOWN_MESSAGE' }));
    expect(() => validateMessage(level, 'solver', 'down', command)).toThrowError(expect.objectContaining({ code: 'UNKNOWN_MESSAGE' }));
  });
  it('negotiates the highest shared contract level', () => {
    expect(agreeLevel(['3.0', level])).toBe(level);
    expect(agreeLevel(['1.0', '1.1'])).toBe('1.1');
    expect(agreeLevel(['3.0', '5.0'])).toBeUndefined();
    expect(
      validateMessage(level, 'runner', 'up', {
        t: 'hello',
        role: 'runner',
        version: '1.2.0',
        contract: [level],
        manifestVersions: [1],
      }).t,
    ).toBe('hello');
    expect(() =>
      validateMessage(level, 'runner', 'down', {
        t: 'welcome',
        level: '9.9',
        generation: 1,
        packagesRoot: '/packages',
        settings: { workers: 2, heartbeatMs: 1000, maxChunkBytes: 65536 },
      }),
    ).toThrow();
  });

  it('sends intervention cancellation only under contract level 1.1', () => {
    const cancellation = { t: 'cancel-intervention', interventionId: 'verification-1' };

    expect(validateMessage('1.1', 'runner', 'down', cancellation)).toEqual(cancellation);
    expect(() => validateMessage('1.0', 'runner', 'down', cancellation)).toThrowError(expect.objectContaining({ code: 'UNKNOWN_MESSAGE' }));
  });
  it('bounds image chunks and keeps their bytes out of the header', () => {
    expect(validateMessage(level, 'runner', 'up', { t: 'chunk', op: 'op-1', n: CHUNK_MAX_BYTES }).t).toBe('chunk');

    for (const n of [0, CHUNK_MAX_BYTES + 1, 1.5]) {
      expect(() => validateMessage(level, 'runner', 'up', { t: 'chunk', op: 'op-1', n })).toThrow();
    }

    expect(() => validateMessage(level, 'runner', 'up', { t: 'chunk', op: 'op-1', n: 1, data: 'AA==' })).toThrow();
  });
  it('types every reply by its request kind', () => {
    const preferences = { sourceId: 'pt.toonlivre', values: {}, definitions: [] };

    expect(validateMessage(level, 'runner', 'up', { t: 'reply', rid: 1, of: 'preferences', data: preferences }).t).toBe('reply');
    expect(() => validateMessage(level, 'runner', 'up', { t: 'reply', rid: 1, of: 'usage', data: preferences })).toThrow();
    expect(() => validateMessage(level, 'runner', 'up', { t: 'reply', rid: 1, of: 'snapshot', data: {} })).toThrow();
    expect(new Set(REQUEST_KINDS).size).toBe(REQUEST_KINDS.length);
  });
  it('refuses a package load outside the declared fields', () => {
    const load = {
      t: 'request',
      rid: 2,
      of: 'load-revision',
      operationId: 'load-1',
      sourceId: 'pt.toonlivre',
      revision: 'rev-1',
      hash: 'a'.repeat(64),
      packageVersion: 1,
      manifest: {
        manifestVersion: 1,
        entrypoint: 'index.js',
        id: 'pt.toonlivre',
        name: 'ToonLivre',
        language: 'pt-BR',
        version: '1.0.0',
        capabilities: {
          popular: true,
          latestUpdates: true,
          filters: true,
          dynamicFilters: false,
          preferences: true,
          browserVerification: true,
          imageUrlResolution: true,
        },
      },
    };

    expect(validateMessage(level, 'runner', 'down', load).t).toBe('request');
    expect(() => validateMessage(level, 'runner', 'down', { ...load, url: 'https://example.test/package.zip' })).toThrow();
    expect(() => validateMessage(level, 'runner', 'down', { ...load, hash: '../../etc' })).toThrow();
  });
  it('separates private operation results and keeps cookies out of every runner message', () => {
    const result = { ...operation, state: 'SUCCEEDED', result: { opaque: 'private-metadata' } };

    expect(parseOperation(result).result).toEqual(result.result);
    expect(validateMessage(level, 'runner', 'up', { t: 'operation', operation: result }).t).toBe('operation');
    expect(() => parseOperation({ ...operation, cookies: [] })).toThrow();
    expect(() =>
      validate('Session', { id: 's', sourceId: 'pt.toonlivre', generation: 1, revision: 1, status: 'ACTIVE', cookies: 'secret' }),
    ).toThrow();
    // Solver results reach the runner through a one-use delivery file, never by value.
    expect(() =>
      validateMessage(level, 'runner', 'down', { t: 'solver-granted', request: 'r', userAgent: 'UA', delivery: 'cookie=value' }),
    ).toThrow();
  });
  it('admits the backup upstream source ID in toLocal and accepted IDs in a loaded manifest in level 1.0', () => {
    const toLocal = {
      t: 'submit',
      operationId: 'identity-1',
      sourceId: 'pt.taosect',
      sourceRevision: 'rev-1',
      method: 'upstream-identity',
      input: { mode: 'offline', direction: 'toLocal', upstreamSourceId: '2254206691424219256', works: [] },
      wait: 'background',
    };
    const load = {
      t: 'request',
      rid: 3,
      of: 'load-revision',
      operationId: 'load-2',
      sourceId: 'pt.taosect',
      revision: 'rev-1',
      hash: 'b'.repeat(64),
      packageVersion: 2,
      manifest: {
        manifestVersion: 1,
        entrypoint: 'index.mjs',
        id: 'pt.taosect',
        name: 'Tao Sect',
        language: 'pt-br',
        version: '1.0.0',
        capabilities: {
          popular: true,
          latestUpdates: true,
          filters: false,
          dynamicFilters: false,
          preferences: false,
          browserVerification: false,
          imageUrlResolution: false,
          upstreamIdentity: 'offline',
        },
        acceptedUpstreamSourceIds: ['784276282691018699', '2254206691424219256'],
      },
    };
    const withoutIds = { ...toLocal, input: { ...toLocal.input, upstreamSourceId: undefined } };

    delete withoutIds.input.upstreamSourceId;

    expect(validateMessage(level, 'runner', 'down', toLocal).t).toBe('submit');
    expect(validateMessage(level, 'runner', 'down', withoutIds).t).toBe('submit');
    expect(parseCommand(toLocal).input).toEqual(toLocal.input);
    expect(validateMessage(level, 'runner', 'down', load).t).toBe('request');

    for (const upstreamSourceId of ['tao-sect', '0784276282691018699', '9223372036854775808x', '']) {
      expect(() => validateMessage(level, 'runner', 'down', { ...toLocal, input: { ...toLocal.input, upstreamSourceId } })).toThrow();
    }

    const toUpstream = { ...toLocal, input: { mode: 'offline', direction: 'toUpstream', upstreamSourceId: '1', works: [] } };

    expect(() => validateMessage(level, 'runner', 'down', toUpstream)).toThrow();

    for (const acceptedUpstreamSourceIds of [[], ['1', '1'], ['tao-sect'], Array.from({ length: 17 }, (_, index) => String(index + 1))]) {
      expect(() =>
        validateMessage(level, 'runner', 'down', { ...load, manifest: { ...load.manifest, acceptedUpstreamSourceIds } }),
      ).toThrow();
    }
  });
  it('declares a schema for every catalogued message type', () => {
    for (const roles of Object.values(messages)) {
      for (const directions of Object.values(roles)) {
        for (const table of Object.values(directions)) {
          for (const schema of Object.values(table)) {
            expect(definitions).toHaveProperty(schema);
          }
        }
      }
    }
  });
});
