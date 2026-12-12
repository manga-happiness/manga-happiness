import { describe, expect, it } from 'vitest';
import { createStandaloneContext, networkKeyForProxy, parseStandaloneConfig } from '../index.js';

describe('standalone runtime configuration', () => {
  it('rejects ambiguous or mistyped configuration instead of ignoring it', () => {
    expect(() => parseStandaloneConfig({ version: 2, sourceId: 'test.source' })).toThrow();
    expect(() => parseStandaloneConfig({ version: 1, sourceId: 'test.source', cookies: [] })).toThrow();
    expect(() => parseStandaloneConfig({ version: 1, sourceId: 'test.source', browser: { headless: 'true' } })).toThrow();
    expect(() =>
      parseStandaloneConfig({
        version: 1,
        sourceId: 'test.source',
        networkKey: 'http://user:secret@proxy',
      }),
    ).toThrow();
    expect(
      parseStandaloneConfig({
        version: 1,
        sourceId: 'test.source',
        preferences: { enabled: false },
      }).preferences?.enabled,
    ).toBe(false);
  });

  it('uses opaque network labels without leaking proxy credentials in public state', async () => {
    const proxy = 'http://user:private-password@127.0.0.1:8888';
    const context = await createStandaloneContext({
      sourceId: 'test.proxy',
      identity: { userAgent: 'Configured/1', policy: 'fixed', proxy },
    });

    try {
      expect(context.session.scope.networkKey).toBe(networkKeyForProxy(proxy));
      expect(JSON.stringify(context.session.publicSnapshot())).not.toMatch(/private-password|user:|8888/);
    } finally {
      await context.close();
    }
  });
});
