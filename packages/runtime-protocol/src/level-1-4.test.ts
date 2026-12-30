import { createHash } from 'node:crypto';
import { describe, expect, it } from 'vitest';
import { CONTRACT_LEVELS, messages, schemas, validateMessage, welcomeLevel } from './index.js';

const file = 'a'.repeat(32);
const solver = { id: 'solver-1', name: 'trawl' };
const identity = { userAgent: 'Mozilla/5.0', policy: 'allow-joint-update' };
const settings = { workers: 2, heartbeatMs: 1000, maxChunkBytes: 65536 };
const session = { id: 'session-1', sourceId: 'pt.toonlivre', generation: 1, revision: 1, status: 'UNVALIDATED' };
const needSolver = {
  t: 'need-solver',
  request: 'solve-1',
  sourceId: 'pt.toonlivre',
  sessionId: 'session-1',
  sessionGeneration: 1,
  interventionId: 'verification-1',
  url: 'https://toonlivre.test/work/1',
  identity,
  wait: 'interactive',
};
const needPage = {
  t: 'need-page',
  request: 'page-1',
  sourceId: 'pt.toonlivre',
  sessionId: 'session-1',
  sessionGeneration: 1,
  url: 'https://toonlivre.test/work/1',
  method: 'GET',
  identity,
  solver: 'solver-1',
  wait: 'background',
};

/** SHA-256 of every schema of level 1.3 as generated before level 1.4, by sorted name. */
const BEFORE_LEVEL_1_4 = '1b9d38f7eb718b47b5470017bc65e54956f33a69f54da831a8973b9e0b10bbc7';

/** Accepted at 1.4 and refused at 1.3, where the field or the message does not exist. */
function onlyFrom14(role: 'runner' | 'solver', direction: 'up' | 'down', message: { t: string }): void {
  expect(validateMessage('1.4', role, direction, message)).toEqual(message);
  expect(() => validateMessage('1.3', role, direction, message)).toThrow();
}

describe('contract level 1.4', () => {
  it('names the solvers a verification already tried and the one that answered', () => {
    onlyFrom14('runner', 'up', { ...needSolver, exclude: ['solver-1', 'solver-2'] } as never);
    onlyFrom14('runner', 'down', {
      t: 'solver-granted',
      request: 'solve-1',
      userAgent: 'UA',
      delivery: file,
      challenge: true,
      solver,
    } as never);
    onlyFrom14('runner', 'down', {
      t: 'solver-failed',
      request: 'solve-1',
      error: { code: 'CHALLENGE_SOLVER_UNAVAILABLE', message: 'Offline', retryable: true },
      solver,
    } as never);
    // A failure without a solver says that none was left, and a solution always names its own.
    expect(
      validateMessage('1.4', 'runner', 'down', {
        t: 'solver-failed',
        request: 'solve-1',
        error: { code: 'CHALLENGE_SOLVER_UNAVAILABLE', message: 'None left', retryable: true },
      }).t,
    ).toBe('solver-failed');
    expect(() =>
      validateMessage('1.4', 'runner', 'down', { t: 'solver-granted', request: 'solve-1', userAgent: 'UA', delivery: file }),
    ).toThrow();
  });

  it('gives the address of the solver to the solver process only, in each request', () => {
    const solve = {
      t: 'request',
      rid: 1,
      of: 'solve',
      sourceId: 'pt.toonlivre',
      url: 'https://toonlivre.test',
      identity,
      timeoutMs: 60000,
    };

    onlyFrom14('solver', 'down', { ...solve, endpoint: 'http://trawl:8191' } as never);
    expect(() => validateMessage('1.4', 'solver', 'down', solve)).toThrow();
    expect(() =>
      validateMessage('1.4', 'runner', 'down', {
        t: 'solver-granted',
        request: 'x',
        userAgent: 'UA',
        delivery: file,
        solver: { ...solver, url: 'http://trawl:8191' },
      }),
    ).toThrow();
    onlyFrom14('solver', 'down', { t: 'welcome', level: '1.4' } as never);
  });

  it('delivers pages by GET or by a form, never by another request', () => {
    onlyFrom14('runner', 'up', needPage as never);
    onlyFrom14('runner', 'up', { ...needPage, method: 'POST', form: 'action=chapters&manga=1' } as never);
    expect(() => validateMessage('1.4', 'runner', 'up', { ...needPage, method: 'POST' })).toThrow();
    expect(() => validateMessage('1.4', 'runner', 'up', { ...needPage, form: 'a=1' })).toThrow();
    expect(() => validateMessage('1.4', 'runner', 'up', { ...needPage, method: 'PUT', form: 'a=1' })).toThrow();
    onlyFrom14('runner', 'down', { t: 'page-ready', request: 'page-1', page: file, delivery: file } as never);

    const deliver = {
      t: 'request',
      rid: 2,
      of: 'deliver-page',
      sourceId: 'pt.toonlivre',
      url: 'https://toonlivre.test/work/1',
      method: 'GET',
      identity,
      timeoutMs: 60000,
      endpoint: 'http://trawl:8191',
    };

    onlyFrom14('solver', 'down', deliver as never);
    onlyFrom14('solver', 'up', { t: 'reply', rid: 2, of: 'deliver-page', data: { page: file, delivery: file } } as never);
  });

  it('says where the User-Agent and the pages of a session come from', () => {
    const message = { t: 'session', session: { ...session, userAgentOrigin: 'SOLVER', pageDelivery: { solver, until: 1000 } } };

    onlyFrom14('runner', 'up', message);
    expect(() => validateMessage('1.4', 'runner', 'up', { t: 'session', session: { ...session, userAgentOrigin: 'OTHER' } })).toThrow();

    const intervention = {
      id: 'verification-1',
      sessionId: 'session-1',
      sourceId: 'pt.toonlivre',
      origin: 'https://toonlivre.test',
      reason: 'CHALLENGE',
      generation: 1,
      operationIds: [],
      state: 'RESOLVED',
      revision: 1,
      createdAt: 1,
      updatedAt: 1,
      expiresAt: 1,
      endReason: 'PAGES_DELIVERED',
    };

    onlyFrom14('runner', 'up', { t: 'intervention', intervention } as never);
  });

  it('sends the sources that accept delivered pages with the settings, in the welcome included', () => {
    const configured = { ...settings, pageDeliverySources: ['pt.toonlivre'] };
    const welcome = { t: 'welcome', level: '1.4', generation: 1, packagesRoot: '/packages', settings: configured };

    onlyFrom14('runner', 'down', welcome);
    onlyFrom14('runner', 'down', { t: 'request', rid: 1, of: 'configure', settings: configured } as never);
    onlyFrom14('runner', 'up', { t: 'reply', rid: 1, of: 'configure', data: configured } as never);
    // The receiver validates a welcome by the level it names, before any level is agreed.
    expect(welcomeLevel(welcome)).toBe('1.4');
    expect(welcomeLevel({ t: 'welcome', level: '9.9' })).toBe('1.0');
    expect(welcomeLevel({ t: 'submit', level: '1.4' })).toBe('1.0');
    expect(welcomeLevel(null)).toBe('1.0');
  });

  it('keeps the schemas of level 1.3 as they were, except for the levels a welcome may name', () => {
    const hash = createHash('sha256');
    const names = Object.keys(schemas)
      .filter((name) => name.endsWith('13'))
      .sort();

    for (const name of names) {
      const schema = structuredClone(schemas[name]) as { $defs: Record<string, { properties: { level: { enum: string[] } } }> };

      for (const welcome of ['Welcome', 'SolverWelcome']) {
        schema.$defs[welcome]!.properties.level.enum = ['1.0', '1.1', '1.2', '1.3'];
      }

      hash.update(name + '\n');
      hash.update(JSON.stringify(schema, null, 2) + '\n');
    }

    expect(hash.digest('hex')).toBe(BEFORE_LEVEL_1_4);
  });

  it('changes only the messages of solvers, pages, sessions and settings', () => {
    expect(CONTRACT_LEVELS.slice(0, 5)).toEqual(['1.0', '1.1', '1.2', '1.3', '1.4']);

    const changed = (role: 'runner' | 'solver', direction: 'up' | 'down') => {
      const before: Record<string, string> = messages['1.3'][role][direction];

      return Object.entries(messages['1.4'][role][direction])
        .filter(([type, name]) => before[type] !== name)
        .map(([type]) => type)
        .sort();
    };

    expect(changed('runner', 'up')).toEqual(['intervention', 'need-page', 'need-solver', 'reply', 'session']);
    expect(changed('runner', 'down')).toEqual(['page-ready', 'request', 'solver-failed', 'solver-granted', 'welcome']);
    expect(changed('solver', 'up')).toEqual(['reply']);
    expect(changed('solver', 'down')).toEqual(['request', 'welcome']);
  });
});
