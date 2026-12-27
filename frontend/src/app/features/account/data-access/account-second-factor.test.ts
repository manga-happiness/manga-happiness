import '@angular/compiler';
import { HttpErrorResponse } from '@angular/common/http';
import { Injector } from '@angular/core';
import { readFileSync } from 'node:fs';
import { expect, it, vi } from 'vitest';
import { AccountSecurityApi } from '../../../core/api/account-security-api.js';
import type { SecondFactorStatus } from '../../../core/api/account-security.models.js';
import { AccountSecondFactor } from './account-second-factor.js';
import { ActiveSessions } from './active-sessions.js';

const refused = (status: number, code: string) => new HttpErrorResponse({ status, error: { code } });
const codes = Array.from({ length: 10 }, (_, index) => `AAAA${index}-BBBB${index}`);
const setupAnswer = {
  secret: 'JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP',
  uri: 'otpauth://totp/Manga%20Happiness:ana%40example.com?secret=JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP&issuer=Manga%20Happiness',
  expiresAt: 1_000,
};

function setup(
  api: Partial<Record<keyof AccountSecurityApi, unknown>>,
  status: SecondFactorStatus = { active: false, recoveryCodesLeft: 0 },
) {
  const sessions = { load: vi.fn(async () => {}) };
  const injector = Injector.create({
    providers: [
      AccountSecondFactor,
      { provide: AccountSecurityApi, useValue: { secondFactor: vi.fn(async () => status), ...api } },
      { provide: ActiveSessions, useValue: sessions },
    ],
  });

  return { factor: injector.get(AccountSecondFactor), sessions };
}

it('activates with the current password and a code, then shows the recovery codes once', async () => {
  let wrongPassword = true;
  const startSetup = vi.fn(async () => {
    if (wrongPassword) {
      throw refused(422, 'CURRENT_PASSWORD_INVALID');
    }

    return setupAnswer;
  });
  let wrongCode = true;
  const confirm = vi.fn(async () => {
    if (wrongCode) {
      throw refused(422, 'INVALID_SECOND_FACTOR');
    }

    return { codes };
  });
  const f = setup({ startSetup, confirm });

  await f.factor.load();
  expect(f.factor.status()).toEqual({ active: false, recoveryCodesLeft: 0 });
  f.factor.open('setup-password');
  expect(f.factor.flow()).toBe('setup-password');

  expect(await f.factor.startSetup('')).toBe(false);
  expect(f.factor.fieldErrors().password).toBe('auth.passwordRequired');
  expect(startSetup).not.toHaveBeenCalled();

  // A wrong password creates no secret and shows a translated error on its field.
  expect(await f.factor.startSetup('errada')).toBe(false);
  expect(f.factor.fieldErrors().password).toBe('accountErrors.CURRENT_PASSWORD_INVALID');
  expect(f.factor.setup()).toBeNull();
  expect(f.factor.flow()).toBe('setup-password');

  wrongPassword = false;
  expect(await f.factor.startSetup('certa')).toBe(true);
  expect(startSetup).toHaveBeenLastCalledWith('certa');
  expect(f.factor.flow()).toBe('setup-code');
  const pending = f.factor.setup();

  expect(pending?.secret).toBe(setupAnswer.secret);
  expect(pending?.uri).toBe(setupAnswer.uri);
  expect(pending?.qrCode.startsWith('data:image/svg+xml;base64,')).toBe(true);
  expect(atob(pending!.qrCode.slice('data:image/svg+xml;base64,'.length))).toMatch(/^<svg xmlns="http:\/\/www\.w3\.org\/2000\/svg"/);

  expect(await f.factor.confirm('12345')).toBe(false);
  expect(f.factor.fieldErrors().code).toBe('secondFactor.codeInvalid');
  expect(confirm).not.toHaveBeenCalled();

  // A wrong code keeps the setup and asks again.
  expect(await f.factor.confirm('000000')).toBe(false);
  expect(f.factor.fieldErrors().code).toBe('accountErrors.INVALID_SECOND_FACTOR');
  expect(f.factor.flow()).toBe('setup-code');
  expect(f.factor.setup()).not.toBeNull();

  wrongCode = false;
  expect(await f.factor.confirm('123 456')).toBe(true);
  expect(confirm).toHaveBeenLastCalledWith('123456');
  expect(f.factor.flow()).toBe('codes');
  expect(f.factor.codes()).toEqual(codes);
  expect(f.factor.setup()).toBeNull();
  expect(f.factor.status()).toEqual({ active: true, recoveryCodesLeft: 10 });
  expect(f.factor.notice()).toBe('account.secondFactor.enabled');
  // Activating ended the other sessions: the list is read again.
  expect(f.sessions.load).toHaveBeenCalledOnce();

  // Once stored, the codes cannot be seen again.
  f.factor.finish();
  expect(f.factor.codes()).toBeNull();
  expect(f.factor.flow()).toBe('idle');
});

it('forgets a pending secret on cancel, on leaving the screen and when the setup expired', async () => {
  const confirm = vi.fn(async () => Promise.reject(refused(409, 'SECOND_FACTOR_SETUP_EXPIRED')));
  const f = setup({ startSetup: async () => setupAnswer, confirm });

  f.factor.open('setup-password');
  await f.factor.startSetup('certa');
  expect(f.factor.setup()).not.toBeNull();
  f.factor.cancel();
  expect(f.factor.setup()).toBeNull();
  expect(f.factor.flow()).toBe('idle');

  f.factor.open('setup-password');
  await f.factor.startSetup('certa');
  f.factor.ngOnDestroy();
  expect(f.factor.setup()).toBeNull();

  f.factor.open('setup-password');
  await f.factor.startSetup('certa');
  expect(await f.factor.confirm('123456')).toBe(false);
  expect(f.factor.setup()).toBeNull();
  expect(f.factor.flow()).toBe('setup-password');
  expect(f.factor.error()).toEqual({ key: 'accountErrors.SECOND_FACTOR_SETUP_EXPIRED' });
});

it('generates new recovery codes with the password and a code', async () => {
  const regenerateRecoveryCodes = vi.fn(async () => ({ codes }));
  const f = setup({ regenerateRecoveryCodes }, { active: true, recoveryCodesLeft: 2 });

  await f.factor.load();
  expect(f.factor.fewCodesLeft()).toBe(true);
  f.factor.open('regenerate');
  expect(await f.factor.regenerate('', 'abc')).toBe(false);
  expect(f.factor.fieldErrors()).toEqual({ password: 'auth.passwordRequired', code: 'secondFactor.codeInvalid' });
  expect(await f.factor.regenerate('certa', '654321')).toBe(true);
  expect(regenerateRecoveryCodes).toHaveBeenCalledExactlyOnceWith('certa', '654321');
  expect(f.factor.codes()).toEqual(codes);
  expect(f.factor.fewCodesLeft()).toBe(false);
  expect(f.factor.notice()).toBe('account.secondFactor.regenerated');
});

it('turns off with the password and a code of the app or a recovery code', async () => {
  let wrong = true;
  const disable = vi.fn(async () => {
    if (wrong) {
      throw refused(422, 'INVALID_SECOND_FACTOR');
    }

    return null;
  });
  const f = setup({ disable }, { active: true, recoveryCodesLeft: 10 });

  await f.factor.load();
  f.factor.open('disable');
  // A wrong code keeps the second factor and shows a translated error.
  expect(await f.factor.disable('certa', '111111', false)).toBe(false);
  expect(disable).toHaveBeenLastCalledWith('certa', { code: '111111' });
  expect(f.factor.fieldErrors().code).toBe('accountErrors.INVALID_SECOND_FACTOR');
  expect(f.factor.status()?.active).toBe(true);
  expect(f.factor.flow()).toBe('disable');

  expect(await f.factor.disable('certa', ' ', true)).toBe(false);
  expect(f.factor.fieldErrors().code).toBe('secondFactor.recoveryRequired');

  wrong = false;
  expect(await f.factor.disable('certa', ' abcde-fghij ', true)).toBe(true);
  expect(disable).toHaveBeenLastCalledWith('certa', { recoveryCode: 'abcde-fghij' });
  expect(f.factor.status()).toEqual({ active: false, recoveryCodesLeft: 0 });
  expect(f.factor.flow()).toBe('idle');
  expect(f.factor.notice()).toBe('account.secondFactor.disabled');
});

it('follows the server when the second factor changed elsewhere', async () => {
  const secondFactor = vi.fn(async () => ({ active: true, recoveryCodesLeft: 10 }));
  const f = setup({ secondFactor, startSetup: async () => Promise.reject(refused(409, 'SECOND_FACTOR_ACTIVE')) });

  f.factor.open('setup-password');
  await f.factor.startSetup('certa');
  expect(f.factor.error()).toEqual({ key: 'accountErrors.SECOND_FACTOR_ACTIVE' });
  expect(f.factor.flow()).toBe('idle');
  await vi.waitFor(() => expect(f.factor.status()?.active).toBe(true));
});

it('shows the QR code as an image, the secret, the otpauth link and the codes with copy and download', () => {
  const template = readFileSync(new URL('../second-factor-section/second-factor-section.html', import.meta.url), 'utf8');
  const component = readFileSync(new URL('../second-factor-section/second-factor-section.ts', import.meta.url), 'utf8');

  expect(template).toContain('<img class="qr-code"');
  expect(template).toContain('[src]="setup.qrCode"');
  expect(template).toContain('{{ grouped(setup.secret) }}');
  expect(template).toContain('[href]="setup.uri"');
  expect(template).toContain('[href]="codesFile()" [attr.download]="codesFileName()"');
  expect(template).toContain('(click)="copy(codes)"');
  expect(template).toContain("'account.secondFactor.codes.warning'");
  // Every flow is a form submitted by keyboard, and every action a button.
  expect(template.match(/<form [^>]*\(ngSubmit\)=/g)).toHaveLength(4);
  expect(template).not.toMatch(/<(?:div|span|li|p)[^>]*\(click\)/);
  // The secret never reaches the DOM as markup nor the console.
  expect(template).not.toContain('innerHTML');
  expect(component).not.toMatch(/bypassSecurityTrust|console\./);
});
