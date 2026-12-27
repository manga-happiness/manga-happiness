import '@angular/compiler';
import { HttpErrorResponse } from '@angular/common/http';
import { readFileSync } from 'node:fs';
import { Injector, runInInjectionContext } from '@angular/core';
import { Router } from '@angular/router';
import type { ActivatedRouteSnapshot, RouterStateSnapshot } from '@angular/router';
import { expect, it, vi } from 'vitest';
import { AuthApi } from '../../../core/api/auth-api.js';
import { anonymousOnly } from '../../../core/auth/auth.guards.js';
import { AuthSession } from '../../../core/auth/auth-session.js';
import { SignIn } from './sign-in.js';

function setup(api: Partial<Record<keyof AuthApi, unknown>>) {
  const auth = { signedIn: vi.fn(), showNotice: vi.fn(), takeReturnUrl: vi.fn(() => '/downloads') };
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

const ana = { id: '1', username: 'ana', role: 'reader' as const };

it('asks for the code after a correct password and signs in only with a valid one', async () => {
  const login = vi.fn(async () => ({ step: 'second-factor' as const }));
  let refuse = true;
  const completeSecondFactor = vi.fn(async () => {
    if (refuse) {
      throw refused(422, { code: 'INVALID_SECOND_FACTOR' });
    }

    return { user: ana };
  });
  const f = setup({ login, completeSecondFactor });

  await f.form.login('ana', 'right');
  expect(f.form.step()).toBe('second-factor');
  expect(f.form.recovery()).toBe(false);
  expect(f.auth.signedIn).not.toHaveBeenCalled();
  expect(f.router.navigateByUrl).not.toHaveBeenCalled();

  await f.form.verify('12 34');
  expect(f.form.fieldErrors()).toEqual({ code: 'secondFactor.codeInvalid' });
  expect(completeSecondFactor).not.toHaveBeenCalled();

  // A wrong code stays on the code step, on its field.
  await f.form.verify('000000');
  expect(completeSecondFactor).toHaveBeenLastCalledWith({ code: '000000' });
  expect(f.form.step()).toBe('second-factor');
  expect(f.form.fieldErrors()).toEqual({ code: 'accountErrors.INVALID_SECOND_FACTOR' });
  expect(f.form.error()).toBeNull();

  refuse = false;
  await f.form.verify(' 123 456 ');
  expect(completeSecondFactor).toHaveBeenLastCalledWith({ code: '123456' });
  expect(f.auth.signedIn).toHaveBeenCalledExactlyOnceWith(ana);
  expect(f.auth.showNotice).not.toHaveBeenCalled();
  expect(f.router.navigateByUrl).toHaveBeenCalledExactlyOnceWith('/downloads', { replaceUrl: true });
});

it('returns to the password with a translated message when the code step ended', async () => {
  const completeSecondFactor = vi.fn(async () => Promise.reject(refused(401, { code: 'INVALID_CREDENTIALS' })));
  const f = setup({ login: async () => ({ step: 'second-factor' }), completeSecondFactor });

  await f.form.login('ana', 'right');
  await f.form.verify('123456');
  expect(f.form.step()).toBe('password');
  expect(f.form.error()).toEqual({ key: 'auth.secondFactor.expired' });
  expect(f.auth.signedIn).not.toHaveBeenCalled();

  // Throttling keeps the code step and shows the wait.
  await f.form.login('ana', 'right');
  completeSecondFactor.mockRejectedValueOnce(refused(429, { code: 'TOO_MANY_ATTEMPTS', retryAfterSeconds: 30 }));
  await f.form.verify('123456');
  expect(f.form.step()).toBe('second-factor');
  expect(f.form.error()).toEqual({ key: 'accountErrors.TOO_MANY_ATTEMPTS', params: { seconds: 30 } });

  f.form.backToPassword();
  expect(f.form.step()).toBe('password');
  expect(f.form.error()).toBeNull();
});

it('accepts a recovery code instead and warns when few are left', async () => {
  const completeSecondFactor = vi.fn(async () => ({ user: ana, recoveryCodesLeft: 3 }));
  const f = setup({ login: async () => ({ step: 'second-factor' }), completeSecondFactor });

  await f.form.login('ana', 'right');
  f.form.useRecoveryCode(true);
  expect(f.form.recovery()).toBe(true);
  await f.form.verify('  ');
  expect(f.form.fieldErrors()).toEqual({ code: 'secondFactor.recoveryRequired' });
  await f.form.verify(' abcde-fghij ');
  expect(completeSecondFactor).toHaveBeenCalledExactlyOnceWith({ recoveryCode: 'abcde-fghij' });
  expect(f.auth.signedIn).toHaveBeenCalledExactlyOnceWith(ana);
  expect(f.auth.showNotice).toHaveBeenCalledExactlyOnceWith('auth.secondFactor.fewCodesLeft', { count: 3 });
  expect(f.router.navigateByUrl).toHaveBeenCalledWith('/downloads', { replaceUrl: true });

  // More than three left: no warning.
  const many = setup({
    login: async () => ({ step: 'second-factor' }),
    completeSecondFactor: async () => ({ user: ana, recoveryCodesLeft: 4 }),
  });

  await many.form.login('ana', 'right');
  many.form.useRecoveryCode(true);
  await many.form.verify('abcde-fghij');
  expect(many.auth.showNotice).not.toHaveBeenCalled();
});

it('offers the code step accessibly, in the same form flow as the password', () => {
  const template = readFileSync(new URL('../login-page/login-page.html', import.meta.url), 'utf8');

  expect(template).toContain('(ngSubmit)="verify()"');
  expect(template).toContain('autocomplete="one-time-code"');
  expect(template).toContain('inputmode="numeric"');
  expect(template).toContain('<label for="login-code">');
  expect(template).toMatch(/<button type="button" class="text-button"[^>]*\(click\)="toggleRecovery\(\)"/);
  expect(template).toMatch(/<button type="button" class="text-button" \(click\)="back\(\)"/);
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
