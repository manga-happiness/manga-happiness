import '@angular/compiler';
import { HttpErrorResponse } from '@angular/common/http';
import { readFileSync } from 'node:fs';
import { Injector } from '@angular/core';
import { expect, it, vi } from 'vitest';
import { AuthApi } from '../../../core/api/auth-api.js';
import { PasswordChange } from './password-change.js';

function setup(changePassword: (current: string, next: string) => Promise<null>) {
  const injector = Injector.create({
    providers: [PasswordChange, { provide: AuthApi, useValue: { changePassword } }],
  });

  return injector.get(PasswordChange);
}

it('requires the current password and only the minimum length for the new one', async () => {
  const call = vi.fn(async () => null);
  const change = setup(call);

  expect(await change.change('', '12345')).toBe(false);
  expect(change.currentError()).toBe('auth.passwordRequired');
  expect(change.newError()).toBe('password.tooShort');
  expect(call).not.toHaveBeenCalled();
  expect(await change.change('antiga', '123456')).toBe(true);
  expect(call).toHaveBeenCalledWith('antiga', '123456');
  expect(change.changed()).toBe(true);
});

it('shows a wrong current password on its field and other failures as an alert', async () => {
  let failure = new HttpErrorResponse({ status: 422, error: { code: 'CURRENT_PASSWORD_INVALID' } });
  const change = setup(async () => Promise.reject(failure));

  expect(await change.change('errada', 'novasenha')).toBe(false);
  expect(change.currentError()).toBe('accountErrors.CURRENT_PASSWORD_INVALID');
  expect(change.changed()).toBe(false);
  failure = new HttpErrorResponse({ status: 0 });
  await change.change('errada', 'novasenha');
  expect(change.error()).toBe('errors.connection');
  expect(change.busy()).toBe(false);
});

it('offers the language on the Preferências screen, not on the account or settings screens', () => {
  const read = (path: string) => readFileSync(new URL(path, import.meta.url), 'utf8');

  expect(read('../../preferences/interface-settings/interface-settings.html')).toContain('id="interface-language"');
  expect(read('../account-page/account-page.html')).not.toContain('interface-language');
  expect(read('../account-page/account-page.ts')).not.toContain('Language');
  expect(read('../../settings/settings-page/settings-page.html')).not.toContain('interface-language');
  expect(read('../../settings/settings-page/settings-page.ts')).not.toContain('Language');
});
