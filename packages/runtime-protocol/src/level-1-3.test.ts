import { createHash } from 'node:crypto';
import { describe, expect, it } from 'vitest';
import { CONTRACT_LEVELS, messages, schemas, validateMessage } from './index.js';

const session = {
  browser: 'browser-1',
  sourceId: 'pt.toonlivre',
  sessionId: 'session-1',
  sessionGeneration: 1,
  interventionId: 'verification-1',
  url: 'https://toonlivre.test/work/1',
  identity: { userAgent: 'Mozilla/5.0', policy: 'allow-joint-update' },
  human: true,
  timeoutMs: 120000,
};
const automatic: Record<string, unknown> = { ...session, human: false, wait: 'background' };

delete automatic.interventionId;

/** SHA-256 of every schema of level 1.2 as generated before level 1.3, by sorted name. */
const BEFORE_LEVEL_1_3 = '4cb3059a2c13139c85d3723b4c3d3b0fc43f6b47991cf079a49bdc78ab52e4f7';

describe('contract level 1.3', () => {
  it('names the language of a browser only from level 1.3', () => {
    for (const request of [session, automatic]) {
      const open = { t: 'open-browser', ...request };

      expect(validateMessage('1.3', 'runner', 'up', { ...open, language: 'pt-BR' }).t).toBe('open-browser');
      expect(validateMessage('1.3', 'runner', 'up', open).t).toBe('open-browser');
      expect(() => validateMessage('1.2', 'runner', 'up', { ...open, language: 'pt-BR' })).toThrow();
      expect(() => validateMessage('1.3', 'runner', 'up', { ...open, language: 'pt-BR --no-sandbox' })).toThrow();
    }

    const request = { t: 'request', rid: 1, of: 'open-browser', ...session };

    expect(validateMessage('1.3', 'solver', 'down', { ...request, language: 'pt-BR' }).t).toBe('request');
    expect(() => validateMessage('1.2', 'solver', 'down', { ...request, language: 'pt-BR' })).toThrow();
  });

  it('keeps the schemas of level 1.2 as they were, except for the levels a welcome may name', () => {
    const hash = createHash('sha256');
    const names = Object.keys(schemas)
      .filter((name) => name.endsWith('12'))
      .sort();

    for (const name of names) {
      const schema = structuredClone(schemas[name]) as { $defs: Record<string, { properties: { level: { enum: string[] } } }> };

      for (const welcome of ['Welcome', 'SolverWelcome']) {
        schema.$defs[welcome]!.properties.level.enum = ['1.0', '1.1', '1.2'];
      }

      hash.update(name + '\n');
      hash.update(JSON.stringify(schema, null, 2) + '\n');
    }

    expect(hash.digest('hex')).toBe(BEFORE_LEVEL_1_3);
  });

  it('adds only the browser messages to the catalogue', () => {
    expect(CONTRACT_LEVELS.slice(0, 4)).toEqual(['1.0', '1.1', '1.2', '1.3']);
    expect(messages['1.3'].runner.down).toEqual(messages['1.2'].runner.down);
    expect(messages['1.3'].solver.up).toEqual(messages['1.2'].solver.up);
    expect(messages['1.3'].runner.up).toEqual({ ...messages['1.2'].runner.up, 'open-browser': 'OpenBrowser13' });
    expect(messages['1.3'].solver.down).toEqual({ ...messages['1.2'].solver.down, request: 'SolverRequest13' });
  });
});
