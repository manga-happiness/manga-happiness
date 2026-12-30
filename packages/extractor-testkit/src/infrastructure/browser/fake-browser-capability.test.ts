import { describe, expect, it } from 'vitest';
import { SourceError } from '@manga-happiness/extractor-sdk';
import { FakeBrowserCapability } from './fake-browser-capability.js';
import { FakeBrowserPage } from './fake-browser-page.js';
import { FakeCheckPage } from './fake-check-page.js';

const task = { url: 'https://source.test/robots.txt', origin: 'https://source.test', reason: 'keys', timeoutMs: 1000 };

describe('fake browser tasks', () => {
  it('runs tasks on a page with a programmable evaluate', async () => {
    const page = new FakeBrowserPage({ evaluate: (_script, argument) => ({ prefix: String(argument) }) });
    const browser = new FakeBrowserCapability({ page: () => page });
    const result = await browser.run({
      ...task,
      run: async (opened) => {
        await opened.goto(task.url);

        return opened.evaluate!('(value) => value', 'utl');
      },
    });

    expect(result).toEqual({ prefix: 'utl' });
    expect(page.visited).toEqual([task.url]);
    expect(page.evaluations).toEqual([{ script: '(value) => value', argument: 'utl' }]);
    expect(browser.tasks).toHaveLength(1);
  });

  it('reports script failures by reason only', async () => {
    const page = new FakeBrowserPage({
      evaluate: (script) => {
        if (script === 'throw') {
          throw new Error('private page text');
        }

        return script === 'large' ? 'x'.repeat(1024 * 1024 + 1) : (undefined as never);
      },
    });

    for (const [script, reason] of [
      ['throw', 'SCRIPT_ERROR'],
      ['large', 'RESULT_TOO_LARGE'],
      ['undefined', 'NOT_JSON'],
    ]) {
      const failure = await page.evaluate(script!).catch((error: unknown) => error);

      expect(failure).toMatchObject({ code: 'BROWSER_FAILED', details: { reason } });
      expect(String((failure as Error).message)).not.toContain('private');
    }
  });

  it('ends tasks past their time and fails as a host without a browser would', async () => {
    await expect(new FakeBrowserCapability().run({ ...task, timeoutMs: 10, run: () => new Promise(() => {}) })).rejects.toMatchObject({
      code: 'BROWSER_FAILED',
      details: { reason: 'TIMEOUT' },
    });

    const unavailable = new FakeBrowserCapability({ failure: () => new SourceError('BROWSER_UNAVAILABLE', 'No browser') });

    await expect(unavailable.run({ ...task, run: async () => null })).rejects.toMatchObject({ code: 'BROWSER_UNAVAILABLE' });
    await expect(new FakeBrowserCapability().resolve({} as never)).rejects.toMatchObject({ code: 'UNSUPPORTED_CAPABILITY' });
  });
});

describe('fake verifications with an automatic way', () => {
  const verification = {
    ...task,
    reference: { chapterId: '1' },
    collect: async () => 'person',
    validate: (value: string) => value !== 'refused',
  };

  it('collects on the page of the check and lets the source judge the result', async () => {
    let state = 'asked';
    const page = new FakeCheckPage({ evaluate: () => state, pass: () => Boolean((state = 'opened')) });
    const browser = new FakeBrowserCapability({ checkPage: () => page });
    const result = await browser.resolve({
      ...verification,
      automatic: {
        checks: ['turnstile'],
        collect: async (opened) => {
          await opened.goto(task.url);
          const before = await opened.evaluate<string>('state');

          return (await opened.pass('turnstile')) ? `${before} ${await opened.evaluate<string>('state')}` : 'refused';
        },
      },
    });

    expect(result).toBe('asked opened');
    expect([page.visited, page.passed]).toEqual([[task.url], ['turnstile']]);
    expect(browser.verifications).toHaveLength(1);
  });

  it('refuses what a host would refuse', async () => {
    const browser = new FakeBrowserCapability({ checkPage: () => new FakeCheckPage({ pass: () => false }) });
    const pass = async (opened: { pass(check: 'turnstile'): Promise<boolean> }) =>
      (await opened.pass('turnstile')) ? 'passed' : 'refused';

    await expect(browser.resolve({ ...verification, automatic: { checks: ['turnstile'], collect: pass } })).rejects.toMatchObject({
      code: 'INVALID_RESPONSE',
    });
    await expect(browser.resolve({ ...verification, automatic: { checks: [], collect: pass } })).rejects.toMatchObject({
      code: 'INVALID_ARGUMENT',
    });
    await expect(browser.resolve(verification)).rejects.toMatchObject({ code: 'UNSUPPORTED_CAPABILITY' });
  });
});
