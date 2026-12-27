import '@angular/compiler';
import { HttpContext, HttpErrorResponse, HttpRequest, HttpResponse } from '@angular/common/http';
import type { HttpEvent, HttpHandlerFn } from '@angular/common/http';
import { Injector, runInInjectionContext } from '@angular/core';
import { Router, UrlTree } from '@angular/router';
import type { ActivatedRouteSnapshot, RouterStateSnapshot } from '@angular/router';
import { firstValueFrom, of, throwError } from 'rxjs';
import type { Observable } from 'rxjs';
import { describe, expect, it, vi } from 'vitest';
import { AUTH_STATUS_CHECK, AuthApi } from '../api/auth-api.js';
import type { CurrentUser } from '../api/auth.models.js';
import { roleIncludes, validPassword, validUsername } from '../api/auth.models.js';
import { anonymousOnly, authenticated, minimumRole, setupRequired } from './auth.guards.js';
import { authInterceptor } from './auth.interceptor.js';
import { AuthSession, internalUrl } from './auth-session.js';

const user = (role: CurrentUser['role']): CurrentUser => ({ id: 'u1', username: 'Ana', role });
const failure = (status: number, code?: string) => new HttpErrorResponse({ status, error: code ? { code } : null, url: 'api/x' });

function setup(api: Partial<Record<keyof AuthApi, unknown>>, url = '/downloads') {
  const router = {
    url,
    currentNavigation: vi.fn<() => Pick<NonNullable<ReturnType<Router['currentNavigation']>>, 'extractedUrl' | 'finalUrl'> | null>(
      () => null,
    ),
    serializeUrl: (tree: UrlTree) => (tree as UrlTree & { target: string }).target,
    navigateByUrl: vi.fn(async (target: string) => {
      router.url = target;

      return true;
    }),
    parseUrl: (target: string) => Object.assign(new UrlTree(), { target }),
  };
  const injector = Injector.create({
    providers: [AuthSession, { provide: AuthApi, useValue: api }, { provide: Router, useValue: router }],
  });
  const auth = injector.get(AuthSession);
  const guard = (fn: ReturnType<typeof minimumRole>, target = '/downloads') =>
    runInInjectionContext(injector, () => fn({} as ActivatedRouteSnapshot, { url: target } as RouterStateSnapshot)) as Promise<
      boolean | (UrlTree & { target: string })
    >;

  return { auth, router, injector, guard };
}

describe('account rules shared with the backend', () => {
  it('validates usernames and passwords and orders roles', () => {
    expect(validUsername('  Ana.M_2-x ')).toBe(true);
    expect(validUsername('a b')).toBe(false);
    expect(validUsername('a'.repeat(65))).toBe(false);
    expect(validPassword('123456')).toBe(true);
    expect(validPassword('12345')).toBe(false);
    expect(validPassword('😀'.repeat(6))).toBe(true);
    expect(roleIncludes('admin', 'curator')).toBe(true);
    expect(roleIncludes('reader', 'curator')).toBe(false);
    expect(roleIncludes(null, 'reader')).toBe(false);
  });

  it('returns only to internal screens other than login and setup', () => {
    expect(internalUrl('/downloads?x=1')).toBe('/downloads?x=1');

    for (const url of ['https://evil.example', '//evil.example', '/\\evil', '/login', '/setup?x', '', null]) {
      expect(internalUrl(url)).toBeUndefined();
    }
  });
});

describe('AuthSession', () => {
  it('confirms a shared session revocation and preserves the original screen', async () => {
    const me = vi
      .fn<(context?: HttpContext) => Promise<ReturnType<typeof user>>>(async () => user('curator'))
      .mockRejectedValueOnce(failure(401, 'UNAUTHENTICATED'));
    const f = setup({ me });
    const end = vi.fn();

    f.auth.onSessionEnd(end);
    f.auth.signedIn(user('curator'));

    await f.auth.revalidateEventsSession(false);
    expect(end).toHaveBeenCalledOnce();
    expect(f.auth.status()).toBe('anonymous');
    expect(f.router.url).toBe('/login');
    expect(f.auth.takeReturnUrl()).toBe('/downloads');
    expect(me.mock.lastCall?.[0]?.get(AUTH_STATUS_CHECK)).toBe(true);
  });

  it('preserves a valid new sign-in on a stale notice and on a temporary network failure', async () => {
    const secondUser = { ...user('reader'), id: 'new-user' };
    const me = vi.fn(async () => secondUser).mockRejectedValueOnce(failure(503));
    const f = setup({ me });
    const updated = vi.fn();

    f.auth.onAuthorizationChange(updated);
    f.auth.signedIn(user('admin'));

    await f.auth.revalidateEventsSession(false);
    expect(f.auth.role()).toBe('admin');
    await f.auth.revalidateEventsSession(false);
    expect(f.auth.currentUser()).toEqual(secondUser);
    expect(updated).toHaveBeenCalledTimes(2);
    expect(f.router.navigateByUrl).not.toHaveBeenCalled();
  });

  it('ignores a delayed session verification after local sign-in and announces confirmed changes', async () => {
    const old = Promise.withResolvers<ReturnType<typeof user>>();
    const logout = vi.fn(async () => null);
    const f = setup({ me: () => old.promise, logout });
    const announce = vi.fn();

    f.auth.onSessionAnnouncement(announce);
    const verification = f.auth.revalidateEventsSession(false);

    f.auth.signedIn(user('curator'));
    old.reject(failure(401, 'UNAUTHENTICATED'));
    await verification;
    expect(f.auth.authenticated()).toBe(true);
    expect(announce).toHaveBeenCalledOnce();

    await f.auth.logout();
    expect(announce).toHaveBeenCalledTimes(2);
  });

  it('resolves setup, anonymous and signed-in states once per load', async () => {
    const setupRequiredApi = { setupStatus: vi.fn(async () => ({ required: true })), me: vi.fn() };
    const first = setup(setupRequiredApi);

    expect(await first.auth.ready()).toBe('setup-required');
    await first.auth.ready();
    expect(setupRequiredApi.setupStatus).toHaveBeenCalledOnce();
    expect(setupRequiredApi.me).not.toHaveBeenCalled();

    const anonymous = setup({
      setupStatus: async () => ({ required: false }),
      me: async () => Promise.reject(failure(401, 'UNAUTHENTICATED')),
    });

    expect(await anonymous.auth.ready()).toBe('anonymous');
    expect(anonymous.auth.hasRole('reader')).toBe(false);

    const curator = setup({
      setupStatus: async () => ({ required: false }),
      me: async () => user('curator'),
    });

    expect(await curator.auth.ready()).toBe('authenticated');
    expect(curator.auth.hasRole('reader')).toBe(true);
    expect(curator.auth.hasRole('curator')).toBe(true);
    expect(curator.auth.hasRole('admin')).toBe(false);
  });

  it('shares a fresh setup and user check and gives guards the fresh result', async () => {
    const setupStatus = vi.fn(async () => ({ required: false })).mockResolvedValueOnce({ required: true });
    const me = vi.fn(async () => user('admin'));
    const f = setup({ setupStatus, me });

    expect(await f.auth.ready()).toBe('setup-required');
    const check = f.auth.recheck();

    expect(f.auth.recheck()).toBe(check);
    expect(f.auth.ready()).toBe(check);
    expect(await check).toBe('authenticated');
    expect(setupStatus).toHaveBeenCalledTimes(2);
    expect(me).toHaveBeenCalledOnce();
    expect(f.auth.ready()).toBe(check);
  });

  it('clears a signed-in session when the recheck cannot reach the server', async () => {
    const setupStatus = vi.fn(async () => ({ required: false }));
    const f = setup({ setupStatus, me: async () => user('admin') });
    const ended = vi.fn();

    await f.auth.ready();
    f.auth.onSessionEnd(ended);
    setupStatus.mockRejectedValueOnce(failure(0));

    expect(await f.auth.recheck()).toBe('anonymous');
    expect(await f.auth.ready()).toBe('anonymous');
    expect(f.auth.currentUser()).toBeNull();
    expect(ended).toHaveBeenCalledOnce();
  });

  it('signs out without a logout request when the current session was ended from the account screen', async () => {
    const logout = vi.fn(async () => null);
    const f = setup({ logout }, '/account');
    const ended = vi.fn();
    const announced = vi.fn();

    f.auth.onSessionEnd(ended);
    f.auth.onSessionAnnouncement(announced);
    f.auth.signedIn(user('reader'));
    announced.mockClear();
    f.auth.showNotice('auth.secondFactor.fewCodesLeft', { count: 2 });
    expect(f.auth.noticeParams()).toEqual({ count: 2 });

    f.auth.signedOut();
    expect(logout).not.toHaveBeenCalled();
    expect(ended).toHaveBeenCalledOnce();
    expect(announced).toHaveBeenCalledOnce();
    expect(f.auth.status()).toBe('anonymous');
    expect(f.auth.notice()).toBeNull();
    expect(f.auth.noticeParams()).toBeUndefined();
    expect(f.router.navigateByUrl).toHaveBeenLastCalledWith('/login', { replaceUrl: true });
    expect(await f.auth.ready()).toBe('anonymous');
  });

  it('ends the session for every owner on logout and on expiry, remembering the screen', async () => {
    const logout = vi.fn(async () => null);
    const me = vi.fn(async () => user('admin'));
    const f = setup({
      setupStatus: async () => ({ required: false }),
      me,
      logout,
    });

    await f.auth.ready();
    const ended = vi.fn();
    const stop = f.auth.onSessionEnd(ended);

    f.auth.showNotice('auth.roleUnavailable');
    me.mockRejectedValueOnce(failure(401, 'UNAUTHENTICATED'));
    await f.auth.expire('/downloads?tab=1');
    expect(ended).toHaveBeenCalledOnce();
    expect(f.auth.currentUser()).toBeNull();
    expect(f.auth.notice()).toBeNull();
    expect(f.router.navigateByUrl).toHaveBeenLastCalledWith('/login', { replaceUrl: true });
    expect(f.auth.takeReturnUrl()).toBe('/downloads?tab=1');
    expect(f.auth.takeReturnUrl()).toBe('/my-library');

    f.auth.signedIn(user('reader'));
    expect(f.auth.role()).toBe('reader');
    await f.auth.logout();
    expect(logout).toHaveBeenCalledOnce();
    expect(ended).toHaveBeenCalledTimes(2);
    stop();
    f.auth.signedIn(user('reader'));
    me.mockRejectedValueOnce(failure(401, 'UNAUTHENTICATED'));
    await f.auth.expire();
    expect(ended).toHaveBeenCalledTimes(2);
  });

  it('rechecks stale setup state and sends a burst of session failures to login once', async () => {
    const setupStatus = vi.fn(async () => ({ required: false })).mockResolvedValueOnce({ required: true });
    const me = vi.fn(async () => Promise.reject(failure(401, 'UNAUTHENTICATED')));
    const f = setup({ setupStatus, me }, '/settings?tab=server');

    expect(await f.auth.ready()).toBe('setup-required');
    await Promise.all([f.auth.expire(), f.auth.expire(), f.auth.requireSetup()]);

    expect(await f.guard(anonymousOnly)).toBe(true);
    expect(setupStatus).toHaveBeenCalledTimes(2);
    expect(me).toHaveBeenCalledOnce();
    expect(f.router.navigateByUrl).toHaveBeenCalledExactlyOnceWith('/login', { replaceUrl: true });
    expect(f.auth.takeReturnUrl()).toBe('/settings?tab=server');
  });

  it('goes to setup when the recheck confirms no user exists', async () => {
    const f = setup({ setupStatus: async () => ({ required: true }) });
    const ended = vi.fn();

    f.auth.signedIn(user('admin'));
    f.auth.onSessionEnd(ended);
    await f.auth.requireSetup();

    expect(await f.guard(setupRequired)).toBe(true);
    expect(ended).toHaveBeenCalledOnce();
    expect(f.router.navigateByUrl).toHaveBeenCalledExactlyOnceWith('/setup', { replaceUrl: true });
    await f.auth.expire();
    expect(f.router.navigateByUrl).toHaveBeenCalledOnce();
  });

  it('goes to setup when the server loses its users between the two checks', async () => {
    const f = setup({
      setupStatus: async () => ({ required: false }),
      me: async () => Promise.reject(failure(409, 'SETUP_REQUIRED')),
    });

    await f.auth.expire();

    expect(await f.auth.ready()).toBe('setup-required');
    expect(f.router.navigateByUrl).toHaveBeenCalledExactlyOnceWith('/setup', { replaceUrl: true });
  });

  it('lets an in-progress login navigation finish', async () => {
    const f = setup({ setupStatus: async () => ({ required: false }), me: async () => Promise.reject(failure(401)) });

    f.router.currentNavigation.mockReturnValue({ extractedUrl: f.router.parseUrl('/login') });
    await f.auth.expire();

    expect(f.router.navigateByUrl).not.toHaveBeenCalled();
    expect(f.auth.takeReturnUrl()).toBe('/downloads');
  });

  it('stays on the same screen if the recheck finds a valid session', async () => {
    const f = setup({ setupStatus: async () => ({ required: false }), me: async () => user('admin') });
    const ended = vi.fn();

    f.auth.signedIn(user('admin'));
    f.auth.onSessionEnd(ended);
    await f.auth.expire();

    expect(await f.auth.ready()).toBe('authenticated');
    expect(ended).not.toHaveBeenCalled();
    expect(f.router.navigateByUrl).not.toHaveBeenCalled();
  });

  it('reads the role again after a refusal', async () => {
    let role: CurrentUser['role'] = 'curator';
    const f = setup({ setupStatus: async () => ({ required: false }), me: async () => user(role) });

    await f.auth.ready();
    role = 'reader';
    await f.auth.refresh();
    expect(f.auth.role()).toBe('reader');
  });
});

describe('authInterceptor', () => {
  async function intercept(error: HttpErrorResponse, url = 'api/library', context?: HttpContext) {
    const auth = { expire: vi.fn(), requireSetup: vi.fn(), refresh: vi.fn(async () => {}) };
    const injector = Injector.create({ providers: [{ provide: AuthSession, useValue: auth }] });
    const next = vi.fn((): Observable<HttpEvent<unknown>> => throwError(() => error));
    const result = runInInjectionContext(injector, () => authInterceptor(new HttpRequest('GET', url, { context }), next as HttpHandlerFn));

    await expect(firstValueFrom(result)).rejects.toBe(error);
    expect(next).toHaveBeenCalledOnce();

    return auth;
  }

  it('turns session failures into session state without retrying', async () => {
    expect((await intercept(failure(401, 'UNAUTHENTICATED'))).expire).toHaveBeenCalledOnce();
    expect((await intercept(failure(409, 'SETUP_REQUIRED'))).requireSetup).toHaveBeenCalledOnce();
    expect((await intercept(failure(403, 'FORBIDDEN'))).refresh).toHaveBeenCalledOnce();
    const wrong = await intercept(failure(401, 'INVALID_CREDENTIALS'), 'api/auth/login');

    expect(wrong.expire).not.toHaveBeenCalled();
    const other = await intercept(failure(409, 'CATALOG_EXPIRED'));

    expect(other.requireSetup).not.toHaveBeenCalled();
    const external = await intercept(failure(401, 'UNAUTHENTICATED'), 'https://elsewhere/api');

    expect(external.expire).not.toHaveBeenCalled();
  });

  it('passes status check failures back to the check without triggering recovery', async () => {
    const context = new HttpContext().set(AUTH_STATUS_CHECK, true);

    expect((await intercept(failure(401, 'UNAUTHENTICATED'), 'api/me', context)).expire).not.toHaveBeenCalled();
    expect((await intercept(failure(409, 'SETUP_REQUIRED'), 'api/me', context)).requireSetup).not.toHaveBeenCalled();
  });

  it('passes successful responses through', async () => {
    const injector = Injector.create({ providers: [{ provide: AuthSession, useValue: {} }] });
    const response = new HttpResponse({ status: 200, body: { ok: true } });
    const result = runInInjectionContext(injector, () => authInterceptor(new HttpRequest('GET', 'api/me'), () => of(response)));

    expect(await firstValueFrom(result)).toBe(response);
  });
});

describe('route guards', () => {
  const states = {
    setup: { setupStatus: async () => ({ required: true }) },
    anonymous: {
      setupStatus: async () => ({ required: false }),
      me: async () => Promise.reject(failure(401, 'UNAUTHENTICATED')),
    },
    reader: { setupStatus: async () => ({ required: false }), me: async () => user('reader') },
    curator: { setupStatus: async () => ({ required: false }), me: async () => user('curator') },
  };
  const target = (value: unknown) => (value instanceof UrlTree ? (value as UrlTree & { target: string }).target : value);

  it('sends everyone to setup while no user exists', async () => {
    const f = setup(states.setup);

    expect(await f.guard(setupRequired)).toBe(true);
    expect(target(await f.guard(anonymousOnly))).toBe('/setup');
    expect(target(await f.guard(authenticated))).toBe('/setup');
  });

  it('requires a session and returns to the requested screen after sign-in', async () => {
    const f = setup(states.anonymous);

    expect(target(await f.guard(authenticated, '/interventions/i-1'))).toBe('/login');
    expect(await f.guard(anonymousOnly)).toBe(true);
    expect(target(await f.guard(setupRequired))).toBe('/login');
    expect(f.auth.takeReturnUrl()).toBe('/interventions/i-1');
  });

  it('shows the library with a message for screens the role cannot open', async () => {
    const reader = setup(states.reader);

    expect(await reader.guard(authenticated)).toBe(true);
    expect(await reader.guard(minimumRole('reader'))).toBe(true);
    expect(target(await reader.guard(minimumRole('curator')))).toBe('/my-library');
    expect(reader.auth.notice()).toBe('auth.roleUnavailable');
    expect(target(await reader.guard(anonymousOnly))).toBe('/my-library');
    expect(target(await reader.guard(setupRequired))).toBe('/my-library');

    const curator = setup(states.curator);

    expect(await curator.guard(minimumRole('curator'))).toBe(true);
    expect(target(await curator.guard(minimumRole('admin')))).toBe('/my-library');
  });
});
