import { createHash } from 'node:crypto';
import { describe, expect, it } from 'vitest';
import { CONTRACT_LEVELS, messages, schemas, validateMessage } from './index.js';

const solver = { id: 'solver-1', name: 'trawl' };
const identity = { userAgent: 'Mozilla/5.0', policy: 'allow-joint-update' };
const automatic = {
  browser: 'browser-1',
  sourceId: 'pt.toonlivre',
  sessionId: 'session-1',
  sessionGeneration: 1,
  url: 'https://toonlivre.test/work/1',
  identity,
  human: false,
  timeoutMs: 120000,
};
const siteCheck = { t: 'open-browser', ...automatic, siteCheck: true, exclude: ['solver-2'], wait: 'interactive' };
const pass = { action: 'pass', check: 'turnstile', timeoutMs: 30000 };

/** SHA-256 of every schema of level 1.4 as generated before level 1.5, by sorted name. */
const BEFORE_LEVEL_1_5 = '40923075dac8e52c4c84395a7936c073fa960b74bf8750ebf8888d93e947e02f';

/** Accepted at 1.5 and refused at 1.4, where the field, the action or the variant does not exist. */
function onlyFrom15(role: 'runner' | 'solver', direction: 'up' | 'down', message: { t: string }): void {
  expect(validateMessage('1.5', role, direction, message)).toEqual(message);
  expect(() => validateMessage('1.4', role, direction, message)).toThrow();
}

describe('contract level 1.5', () => {
  it('opens the browser of a site check with the solvers the verification already tried', () => {
    onlyFrom15('runner', 'up', siteCheck);
    onlyFrom15('runner', 'up', { ...siteCheck, exclude: [], language: 'pt-BR', deadline: 1000, seed: 'a'.repeat(32) } as never);

    // It is always automatic, and only `siteCheck` tells it from the browser of a task.
    for (const wrong of [{ human: true }, { siteCheck: false }, { interventionId: 'verification-1' }, { exclude: undefined }]) {
      expect(() => validateMessage('1.5', 'runner', 'up', JSON.parse(JSON.stringify({ ...siteCheck, ...wrong })))).toThrow();
    }

    expect(validateMessage('1.5', 'runner', 'up', { t: 'open-browser', ...automatic, wait: 'background' }).t).toBe('open-browser');
  });

  it('names the solver that opened the browser or failed, never its address', () => {
    onlyFrom15('runner', 'down', { t: 'browser-opened', browser: 'browser-1', solver, userAgent: 'Mozilla/5.0 Firefox/159.0' } as never);
    onlyFrom15('runner', 'down', {
      t: 'browser-closed',
      browser: 'browser-1',
      delivery: null,
      lost: true,
      error: { code: 'CHALLENGE_SOLVER_UNAVAILABLE', message: 'Offline', retryable: true },
      solver,
    } as never);
    expect(validateMessage('1.5', 'runner', 'down', { t: 'browser-opened', browser: 'browser-1' }).t).toBe('browser-opened');
    expect(() =>
      validateMessage('1.5', 'runner', 'down', {
        t: 'browser-opened',
        browser: 'browser-1',
        solver: { ...solver, endpoint: 'http://trawl:8191' },
      }),
    ).toThrow();
  });

  it('gives the service and its address to the solver process only', () => {
    const open = { t: 'request', rid: 1, of: 'open-browser', ...automatic, service: 'TRAWL', endpoint: 'http://trawl:8191' };

    onlyFrom15('solver', 'down', open);
    expect(() => validateMessage('1.5', 'solver', 'down', { ...open, service: 'FLARESOLVERR' })).toThrow();
    expect(() => validateMessage('1.5', 'solver', 'down', { ...open, endpoint: undefined })).toThrow();
    onlyFrom15('solver', 'up', {
      t: 'reply',
      rid: 1,
      of: 'open-browser',
      data: { browser: 'browser-1', vnc: false, userAgent: 'Mozilla/5.0 Firefox/159.0' },
    } as never);
  });

  it('asks a page to pass a known check', () => {
    onlyFrom15('runner', 'up', { t: 'browser-call', call: 'call-1', browser: 'browser-1', request: pass } as never);
    onlyFrom15('solver', 'down', { t: 'request', rid: 2, of: 'browser', browser: 'browser-1', request: pass } as never);
    onlyFrom15('solver', 'up', { t: 'reply', rid: 2, of: 'browser', data: { passed: true } } as never);
    onlyFrom15('runner', 'down', { t: 'browser-result', call: 'call-1', result: { passed: false } } as never);
    expect(() =>
      validateMessage('1.5', 'runner', 'up', {
        t: 'browser-call',
        call: 'call-1',
        browser: 'browser-1',
        request: { ...pass, check: 'shapes' },
      }),
    ).toThrow();
  });

  it('keeps the schemas of level 1.4 as they were, except for the levels a welcome may name', () => {
    const hash = createHash('sha256');
    const names = Object.keys(schemas)
      .filter((name) => name.endsWith('14'))
      .sort();

    for (const name of names) {
      const schema = structuredClone(schemas[name]) as { $defs: Record<string, { properties: { level: { enum: string[] } } }> };

      for (const welcome of ['Welcome', 'SolverWelcome', 'Welcome14', 'SolverWelcome14']) {
        schema.$defs[welcome]!.properties.level.enum = ['1.0', '1.1', '1.2', '1.3', '1.4'];
      }

      hash.update(name + '\n');
      hash.update(JSON.stringify(schema, null, 2) + '\n');
    }

    expect(hash.digest('hex')).toBe(BEFORE_LEVEL_1_5);
  });

  it('changes only the messages of browsers', () => {
    expect(CONTRACT_LEVELS).toEqual(['1.0', '1.1', '1.2', '1.3', '1.4', '1.5']);

    const changed = (role: 'runner' | 'solver', direction: 'up' | 'down') => {
      const before: Record<string, string> = messages['1.4'][role][direction];

      return Object.entries(messages['1.5'][role][direction])
        .filter(([type, name]) => before[type] !== name)
        .map(([type]) => type)
        .sort();
    };

    expect(changed('runner', 'up')).toEqual(['browser-call', 'open-browser']);
    expect(changed('runner', 'down')).toEqual(['browser-closed', 'browser-opened', 'browser-result']);
    expect(changed('solver', 'up')).toEqual(['reply']);
    expect(changed('solver', 'down')).toEqual(['request']);
  });
});
