import { describe, expect, it } from 'vitest';
import { IdentityService, SessionManager, InMemorySessionStore } from '../../index.js';

const scope = { sourceId: 'test.identity', accountId: 'default', networkKey: 'proxy-one' };

describe('authorized identity updates', () => {
  it('updates User-Agent/proxy/cookies together and invalidates the previous browser', async () => {
    const session = await new SessionManager(new InMemorySessionStore()).open(scope, {
      identity: { userAgent: 'Old/1', policy: 'fixed' },
    });

    await session.mergeCookies('https://source.test', ['old=discard; Path=/'], session.generation);
    const invalidated: string[] = [];
    const service = new IdentityService({
      async invalidate(id) {
        invalidated.push(id);
      },
    });

    await service.update(session, {
      expectedGeneration: 1,
      userAgent: 'New/2',
      proxy: 'http://127.0.0.1:8888',
      cookies: [{ url: 'https://source.test', cookie: 'new=verified; Path=/; HttpOnly' }],
    });
    expect(session.identity).toEqual({
      userAgent: 'New/2',
      proxy: 'http://127.0.0.1:8888',
      policy: 'fixed',
    });
    expect(session.cookieHeader('https://source.test')).toBe('new=verified');
    expect(session.generation).toBe(2);
    expect(invalidated).toEqual([session.id]);
    expect(session.status).toBe('UNVALIDATED');
  });

  it('does not inject cookies from an incompatible fixed User-Agent or network', async () => {
    const session = await new SessionManager(new InMemorySessionStore()).open(scope, {
      identity: { userAgent: 'Configured/1', policy: 'fixed' },
    });
    const service = new IdentityService();
    const result = {
      generation: 1,
      userAgent: 'Solver/2',
      networkKey: scope.networkKey,
      cookies: [{ url: 'https://source.test', cookie: 'clearance=not-compatible; Path=/' }],
    };

    expect(await service.applySolverResult(session, result)).toEqual({
      applied: false,
      reason: 'USER_AGENT_MISMATCH',
    });
    expect(
      await service.applySolverResult(session, {
        ...result,
        userAgent: 'Configured/1',
        networkKey: 'other-exit',
      }),
    ).toEqual({ applied: false, reason: 'NETWORK_IDENTITY_MISMATCH' });
    expect(session.cookieHeader('https://source.test')).toBe('');
    expect(session.identity.userAgent).toBe('Configured/1');
  });

  it('permits a joint solver identity update only under the authorized policy', async () => {
    const session = await new SessionManager(new InMemorySessionStore()).open(scope, {
      identity: { userAgent: 'Configured/1', policy: 'allow-joint-update' },
    });
    const service = new IdentityService();

    expect(
      await service.applySolverResult(session, {
        generation: 1,
        userAgent: 'Solver/2',
        networkKey: scope.networkKey,
        cookies: [{ url: 'https://source.test', cookie: 'clearance=compatible; Path=/' }],
      }),
    ).toEqual({ applied: true });
    expect(session.identity.userAgent).toBe('Solver/2');
    expect(session.cookieHeader('https://source.test')).toBe('clearance=compatible');
    expect(session.generation).toBe(2);
  });

  it('rejects stale simultaneous updates and validates before changing live identity', async () => {
    const session = await new SessionManager(new InMemorySessionStore()).open(scope);
    const service = new IdentityService();
    const outcomes = await Promise.allSettled([
      service.update(session, { expectedGeneration: 1, userAgent: 'First/1' }),
      service.update(session, { expectedGeneration: 1, userAgent: 'Second/1' }),
    ]);

    expect(outcomes.map((outcome) => outcome.status)).toEqual(['fulfilled', 'rejected']);
    expect(session.identity.userAgent).toBe('First/1');
    await expect(
      service.update(session, {
        expectedGeneration: 2,
        userAgent: 'Invalid/3',
        cookies: [{ url: 'https://source.test', cookie: 'wrong=domain; Domain=other.test' }],
      }),
    ).rejects.toThrow();
    expect(session.identity.userAgent).toBe('First/1');
    expect(session.generation).toBe(2);
  });
});
