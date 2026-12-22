import { createHash } from 'node:crypto';
import { describe, expect, it } from 'vitest';
import { CONTRACT_LEVELS, levelAtLeast, messages, parseCommand, schemas, validateMessage } from './index.js';

const chapter = {
  sourceId: 'jp.mangaplus',
  id: '1000',
  mangaId: '100',
  url: 'https://mangaplus.test/viewer/1000',
  name: 'Chapter 1',
  metadata: {},
};
const thumbnailed = { ...chapter, thumbnailUrl: 'https://mangaplus.test/thumbnails/1000.jpg' };
const submit = (method: string, input: Record<string, unknown>) => ({
  t: 'submit',
  operationId: 'op-1',
  sourceId: 'jp.mangaplus',
  sourceRevision: 'rev-1',
  method,
  input,
  wait: 'interactive',
});
const identity = { userAgent: 'Mozilla/5.0', policy: 'allow-joint-update' };
const automatic = {
  t: 'open-browser',
  browser: 'browser-1',
  sourceId: 'all.mangafire',
  sessionId: 'session-1',
  sessionGeneration: 1,
  url: 'https://mangafire.test/robots.txt',
  identity,
  human: false,
  timeoutMs: 30000,
  wait: 'background',
};

/** SHA-256 of every schema of levels 1.0 and 1.1 as generated before level 1.2, by sorted name. */
const BEFORE_LEVEL_1_2 = '804075620e31640bcc364ab4fb2f11e0cbd37345936da9bf64e5c696f95a1950';

describe('contract level 1.2', () => {
  it('carries a chapter thumbnail only from level 1.2', () => {
    const update = submit('getMangaUpdate', {
      manga: { sourceId: 'jp.mangaplus', id: '100', url: 'https://mangaplus.test/titles/100', title: 'Title', metadata: {} },
      chapters: [thumbnailed],
      fetchDetails: false,
      fetchChapters: true,
    });

    expect(validateMessage('1.2', 'runner', 'down', update).t).toBe('submit');

    for (const level of ['1.0', '1.1'] as const) {
      expect(() => validateMessage(level, 'runner', 'down', update)).toThrowError(expect.objectContaining({ code: 'INVALID_PAYLOAD' }));
      expect(validateMessage(level, 'runner', 'down', { ...update, input: { ...update.input, chapters: [chapter] } }).t).toBe('submit');
    }

    for (const thumbnailUrl of ['/thumbnails/1000.jpg', 'ftp://mangaplus.test/1.jpg', '']) {
      expect(() => parseCommand(submit('getPageList', { chapter: { ...chapter, thumbnailUrl } }))).toThrow();
    }
  });

  it('submits getChapterThumbnail only from level 1.2', () => {
    const thumbnail = submit('getChapterThumbnail', { chapter: thumbnailed });

    expect(validateMessage('1.2', 'runner', 'down', thumbnail).method).toBe('getChapterThumbnail');
    expect(() => validateMessage('1.1', 'runner', 'down', thumbnail)).toThrow();

    const operation = {
      t: 'operation',
      operation: {
        operationId: 'op-1',
        sourceId: 'jp.mangaplus',
        sourceRevision: 'rev-1',
        method: 'getChapterThumbnail',
        sessionId: 'session-1',
        generation: 1,
        revision: 1,
        state: 'STREAMING',
        startedAt: 0,
        updatedAt: 0,
        expiresAt: 1,
        stream: { contentType: 'image/jpeg' },
      },
    };

    expect(validateMessage('1.2', 'runner', 'up', operation).t).toBe('operation');
    expect(() => validateMessage('1.1', 'runner', 'up', operation)).toThrow();
  });

  it('opens automatic browsers without an intervention only from level 1.2', () => {
    expect(validateMessage('1.2', 'runner', 'up', automatic).t).toBe('open-browser');
    expect(validateMessage('1.2', 'runner', 'up', { ...automatic, wait: 'interactive', deadline: 1000 }).t).toBe('open-browser');
    expect(() => validateMessage('1.1', 'runner', 'up', automatic)).toThrow();
    // An automatic browser is never driven by a person and always declares its wait class.
    expect(() => validateMessage('1.2', 'runner', 'up', { ...automatic, human: true })).toThrow();
    expect(() => validateMessage('1.2', 'runner', 'up', { ...automatic, wait: undefined })).toThrow();
    expect(() => validateMessage('1.2', 'runner', 'up', { ...automatic, interventionId: 'verification-1' })).toThrow();

    const session: Record<string, unknown> = { ...automatic };

    delete session.t;
    delete session.wait;

    expect(validateMessage('1.2', 'solver', 'down', { t: 'request', rid: 1, of: 'open-browser', ...session }).t).toBe('request');
    expect(() => validateMessage('1.1', 'solver', 'down', { t: 'request', rid: 1, of: 'open-browser', ...session })).toThrow();

    const closed = {
      t: 'browser-closed',
      browser: 'browser-1',
      delivery: null,
      lost: true,
      error: { code: 'CHALLENGE_SOLVER_TIMEOUT', message: 'No slot in time', retryable: true },
    };

    expect(validateMessage('1.2', 'runner', 'down', closed).t).toBe('browser-closed');
    expect(() => validateMessage('1.1', 'runner', 'down', closed)).toThrow();
  });

  it('evaluates page scripts only from level 1.2, with bounded scripts', () => {
    const call = {
      t: 'browser-call',
      call: 'call-1',
      browser: 'browser-1',
      request: { action: 'evaluate', script: '(input) => ({ prefix: input })', argument: 'utl', timeoutMs: 5000 },
    };

    expect(validateMessage('1.2', 'runner', 'up', call).t).toBe('browser-call');
    expect(() => validateMessage('1.1', 'runner', 'up', call)).toThrow();
    expect(() =>
      validateMessage('1.2', 'runner', 'up', { ...call, request: { ...call.request, script: 'x'.repeat(64 * 1024 + 1) } }),
    ).toThrow();
    expect(() => validateMessage('1.2', 'runner', 'up', { ...call, request: { ...call.request, timeoutMs: undefined } })).toThrow();

    const result = { t: 'browser-result', call: 'call-1', result: { value: { prefix: 'utl' } } };

    expect(validateMessage('1.2', 'runner', 'down', result).t).toBe('browser-result');
    expect(validateMessage('1.2', 'runner', 'down', { ...result, result: { failure: 'SCRIPT_ERROR' } }).t).toBe('browser-result');
    expect(() => validateMessage('1.2', 'runner', 'down', { ...result, result: { failure: 'Error: boom' } })).toThrow();
    expect(() => validateMessage('1.1', 'runner', 'down', result)).toThrow();

    // A result of 1 MiB of JSON still fits its frame.
    const large = { ...result, result: { value: 'x'.repeat(1024 * 1024 - 2) } };

    expect(validateMessage('1.2', 'solver', 'up', { t: 'reply', rid: 1, of: 'browser', data: large.result }).t).toBe('reply');
  });

  it('declares browserAutomation only from level 1.2', () => {
    const load = {
      t: 'request',
      rid: 1,
      of: 'load-revision',
      operationId: 'load-1',
      sourceId: 'all.mangafire',
      revision: 'rev-1',
      hash: 'a'.repeat(64),
      packageVersion: 1,
      manifest: {
        manifestVersion: 1,
        minimumSdk: '1.2.0',
        entrypoint: 'index.js',
        id: 'all.mangafire',
        name: 'MangaFire',
        language: 'all',
        version: '1.2.0',
        capabilities: {
          popular: true,
          latestUpdates: true,
          filters: true,
          dynamicFilters: false,
          preferences: false,
          browserVerification: false,
          imageUrlResolution: false,
          browserAutomation: true,
        },
      },
    };

    expect(validateMessage('1.2', 'runner', 'down', load).t).toBe('request');
    expect(() => validateMessage('1.1', 'runner', 'down', load)).toThrow();
  });

  it('keeps the schemas of levels 1.0 and 1.1 as they were, except for the levels a welcome may name', () => {
    const hash = createHash('sha256');
    const names = Object.keys(schemas)
      .filter((name) => !name.endsWith('12'))
      .sort();

    for (const name of names) {
      const schema = structuredClone(schemas[name]) as { $defs: Record<string, { properties: { level: { enum: string[] } } }> };

      for (const welcome of ['Welcome', 'SolverWelcome']) {
        schema.$defs[welcome]!.properties.level.enum = ['1.0', '1.1'];
      }

      hash.update(name + '\n');
      hash.update(JSON.stringify(schema, null, 2) + '\n');
    }

    expect(names).toHaveLength(50);
    expect(hash.digest('hex')).toBe(BEFORE_LEVEL_1_2);
  });

  it('keeps every earlier level of the catalogue unchanged', () => {
    expect(messages['1.0'].runner.down.submit).toBe('Submit');
    expect(messages['1.1'].runner.down.submit).toBe('Submit');
    expect(messages['1.2'].runner.down.submit).toBe('Submit12');
    expect(messages['1.2'].runner.down['cancel-intervention']).toBe('CancelIntervention');
    expect(CONTRACT_LEVELS).toEqual(['1.0', '1.1', '1.2']);
    expect(levelAtLeast('1.2', '1.2')).toBe(true);
    expect(levelAtLeast('1.1', '1.2')).toBe(false);
    expect(levelAtLeast('9.9', '1.0')).toBe(false);
  });
});
