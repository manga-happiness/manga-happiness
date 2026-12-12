import '@angular/compiler';
import { HttpErrorResponse } from '@angular/common/http';
import { Injector, runInInjectionContext } from '@angular/core';
import { Router } from '@angular/router';
import type { ActivatedRouteSnapshot, RouterStateSnapshot } from '@angular/router';
import { expect, it, vi } from 'vitest';
import { AuthApi } from '../../../core/api/auth-api.js';
import { anonymousOnly } from '../../../core/auth/auth.guards.js';
import { AuthSession } from '../../../core/auth/auth-session.js';
import { SignIn } from './sign-in.js';

function setup(api: Partial<Record<keyof AuthApi, unknown>>) {
  const auth = { signedIn: vi.fn(), takeReturnUrl: vi.fn(() => '/downloads') };
  const router = { navigateByUrl: vi.fn(async () => true) };
  const injector = Injector.create({
    providers: [
      SignIn,
      { provide: AuthApi, useValue: api },
      { provide: AuthSession, useValue: auth },
      { provide: Router, useValue: router },
    ],
  });

  return { form: injector.get(SignIn), auth, router };
}

const refused = (status: number, body: unknown) => new HttpErrorResponse({ status, error: body });

it('validates setup by the 6 character minimum only and signs the administrator in', async () => {
  const setupCall = vi.fn(async () => ({ id: '1', username: 'Ana', role: 'admin' as const }));
  const f = setup({ setup: setupCall });

  await f.form.setup('a b', '12345', '12345');
  expect(f.form.fieldErrors()).toEqual({
    username: 'auth.usernameInvalid',
    password: 'password.tooShort',
  });
  await f.form.setup('Ana', '123456', '123457');
  expect(f.form.fieldErrors()).toEqual({ confirmation: 'password.mismatch' });
  expect(setupCall).not.toHaveBeenCalled();
  await f.form.setup(' Ana ', '123456', '123456');
  expect(setupCall).toHaveBeenCalledWith(' Ana ', '123456');
  expect(f.auth.signedIn).toHaveBeenCalledOnce();
  expect(f.router.navigateByUrl).toHaveBeenCalledWith('/downloads', { replaceUrl: true });
});

it('shows translated sign-in failures and the remaining wait', async () => {
  let failure: unknown = refused(401, { code: 'INVALID_CREDENTIALS' });
  const login = vi.fn(async () => Promise.reject(failure));
  const f = setup({ login });

  await f.form.login(' ', '');
  expect(f.form.fieldErrors()).toEqual({
    username: 'auth.usernameRequired',
    password: 'auth.passwordRequired',
  });
  expect(login).not.toHaveBeenCalled();
  await f.form.login('ana', 'wrong');
  expect(f.form.error()).toEqual({ key: 'accountErrors.INVALID_CREDENTIALS' });
  failure = refused(429, { code: 'TOO_MANY_ATTEMPTS', retryAfterSeconds: 8 });
  await f.form.login('ana', 'right');
  expect(f.form.error()).toEqual({
    key: 'accountErrors.TOO_MANY_ATTEMPTS',
    params: { seconds: 8 },
  });
  expect(f.auth.signedIn).not.toHaveBeenCalled();
  expect(f.form.busy()).toBe(false);
});

it('rechecks a completed setup before the login guard runs', async () => {
  const api = {
    setupStatus: vi.fn(async () => ({ required: false })).mockResolvedValueOnce({ required: true }),
    setup: async () => Promise.reject(refused(409, { code: 'SETUP_ALREADY_COMPLETED' })),
    me: async () => Promise.reject(refused(401, { code: 'UNAUTHENTICATED' })),
  };
  const router = { navigateByUrl: vi.fn(async () => true), parseUrl: vi.fn() };
  const injector = Injector.create({
    providers: [SignIn, AuthSession, { provide: AuthApi, useValue: api }, { provide: Router, useValue: router }],
  });
  const auth = injector.get(AuthSession);
  const form = injector.get(SignIn);

  expect(await auth.ready()).toBe('setup-required');
  router.navigateByUrl.mockImplementation(async () => {
    const allowed = await runInInjectionContext(injector, () =>
      anonymousOnly({} as ActivatedRouteSnapshot, { url: '/login' } as RouterStateSnapshot),
    );

    expect(allowed).toBe(true);

    return true;
  });
  await form.setup('ana', '123456', '123456');

  expect(form.error()).toEqual({ key: 'accountErrors.SETUP_ALREADY_COMPLETED' });
  expect(router.navigateByUrl).toHaveBeenCalledExactlyOnceWith('/login', { replaceUrl: true });
  expect(router.parseUrl).not.toHaveBeenCalled();
});
