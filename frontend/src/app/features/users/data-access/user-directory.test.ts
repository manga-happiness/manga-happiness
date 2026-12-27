import '@angular/compiler';
import { HttpErrorResponse } from '@angular/common/http';
import { DestroyRef, Injector } from '@angular/core';
import { readFileSync } from 'node:fs';
import { expect, it, vi } from 'vitest';
import { UsersApi } from '../../../core/api/users-api.js';
import type { ManagedUser } from '../../../core/api/users.models.js';
import { AuthSession } from '../../../core/auth/auth-session.js';
import { fakeAuthSession } from '../../../core/auth/auth-session.fake.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { UserDirectory } from './user-directory.js';

const ana: ManagedUser = {
  id: 'user-1',
  username: 'ana',
  role: 'admin',
  disabled: false,
  createdAt: 1,
  secondFactor: false,
};
const bia: ManagedUser = {
  id: 'user-2',
  username: 'bia',
  role: 'reader',
  disabled: false,
  createdAt: 2,
  secondFactor: true,
};

function setup(api: Partial<Record<keyof UsersApi, unknown>>, accept = true) {
  const auth = fakeAuthSession('admin');
  const refresh = vi.spyOn(auth, 'refresh');
  const confirmation = { ask: vi.fn(async () => accept) };
  const injector = Injector.create({
    providers: [
      UserDirectory,
      { provide: UsersApi, useValue: { list: async () => [ana, bia], ...api } },
      { provide: AuthSession, useValue: auth },
      { provide: Confirmation, useValue: confirmation },
      { provide: DestroyRef, useValue: { onDestroy: () => () => {} } },
    ],
  });

  return { directory: injector.get(UserDirectory), confirmation, refresh };
}

it('lists and creates users with the minimum password length only', async () => {
  const create = vi.fn(async () => ({ ...bia, id: 'user-3', username: 'cora' }));
  const f = setup({ create });

  await f.directory.load();
  expect(f.directory.users().map((u) => u.username)).toEqual(['ana', 'bia']);
  expect(await f.directory.create('co ra', '12345', '12345', 'reader')).toBe(false);
  expect(f.directory.creationErrors()).toEqual({
    username: 'auth.usernameInvalid',
    password: 'password.tooShort',
  });
  expect(await f.directory.create('cora', '123456', '654321', 'curator')).toBe(false);
  expect(f.directory.creationErrors()).toEqual({ confirmation: 'password.mismatch' });
  expect(create).not.toHaveBeenCalled();
  expect(await f.directory.create('cora', '123456', '123456', 'curator')).toBe(true);
  expect(create).toHaveBeenCalledWith('cora', '123456', 'curator');
  expect(f.directory.users()).toHaveLength(3);
  expect(f.directory.status()).toBe('users.created');
});

it('explains why the last administrator cannot change and reads the own role again', async () => {
  let refuse = true;
  const changeRole = vi.fn(async () => {
    if (refuse) {
      throw new HttpErrorResponse({ status: 409, error: { code: 'LAST_ADMINISTRATOR' } });
    }

    return { ...ana, role: 'curator' as const };
  });
  const f = setup({ changeRole });

  await f.directory.load();
  expect(await f.directory.changeRole(ana, 'curator')).toBe(false);
  expect(f.directory.error()).toBe('accountErrors.LAST_ADMINISTRATOR');
  expect(f.directory.users()[0]!.role).toBe('admin');
  refuse = false;
  expect(await f.directory.changeRole(ana, 'curator')).toBe(true);
  expect(f.refresh).toHaveBeenCalledOnce();
  expect(await f.directory.changeRole(bia, 'reader')).toBe(false);
  expect(changeRole).toHaveBeenCalledTimes(2);
});

it('confirms disabling and removal and does nothing when declined', async () => {
  const setDisabled = vi.fn(async () => ({ ...bia, disabled: true }));
  const remove = vi.fn(async () => null);
  const declined = setup({ setDisabled, remove }, false);

  await declined.directory.load();
  expect(await declined.directory.setDisabled(bia, true)).toBe(false);
  expect(await declined.directory.remove(bia)).toBe(false);
  expect(declined.confirmation.ask).toHaveBeenCalledTimes(2);
  expect(setDisabled).not.toHaveBeenCalled();
  expect(remove).not.toHaveBeenCalled();

  const accepted = setup({ setDisabled, remove });

  await accepted.directory.load();
  expect(await accepted.directory.setDisabled(bia, true)).toBe(true);
  expect(accepted.directory.users()[1]!.disabled).toBe(true);
  expect(await accepted.directory.remove(bia)).toBe(true);
  expect(accepted.directory.users().map((u) => u.id)).toEqual(['user-1']);
});

it('protects the only enabled administrator from removal and disabling', async () => {
  const setDisabled = vi.fn(async () => ({ ...ana, disabled: true }));
  const remove = vi.fn(async () => null);
  const f = setup({ setDisabled, remove });

  await f.directory.load();
  expect(f.directory.lastAdministrator()).toBe('user-1');
  expect(await f.directory.remove(ana)).toBe(false);
  expect(await f.directory.setDisabled(ana, true)).toBe(false);
  expect(f.confirmation.ask).not.toHaveBeenCalled();
  expect(remove).not.toHaveBeenCalled();
  expect(setDisabled).not.toHaveBeenCalled();

  const two = setup({
    list: async () => [ana, { ...bia, role: 'admin' as const }],
    remove,
  });

  await two.directory.load();
  expect(two.directory.lastAdministrator()).toBeNull();
  expect(await two.directory.remove(ana)).toBe(true);
  expect(two.directory.lastAdministrator()).toBe('user-2');

  const disabledSecond = setup({
    list: async () => [ana, { ...bia, role: 'admin' as const, disabled: true }],
  });

  await disabledSecond.directory.load();
  expect(disabledSecond.directory.lastAdministrator()).toBe('user-1');
});

it('resets a password only with a valid new one', async () => {
  const resetPassword = vi.fn(async () => null);
  const f = setup({ resetPassword });

  expect(await f.directory.resetPassword(bia, 'short')).toBe(false);
  expect(f.directory.resetError()).toBe('password.tooShort');
  expect(await f.directory.resetPassword(bia, 'novasenha')).toBe(true);
  expect(resetPassword).toHaveBeenCalledWith('user-2', 'novasenha');
  expect(f.directory.status()).toBe('users.passwordReset');
});

it("turns off another account's second factor after a danger confirmation", async () => {
  const disableSecondFactor = vi.fn(async () => null);
  const declined = setup({ disableSecondFactor }, false);

  await declined.directory.load();
  expect(await declined.directory.disableSecondFactor(bia)).toBe(false);
  expect(declined.confirmation.ask).toHaveBeenCalledExactlyOnceWith(
    expect.objectContaining({
      header: 'users.secondFactorConfirm.header',
      params: { username: 'bia' },
      destructive: true,
    }),
    expect.anything(),
  );
  expect(disableSecondFactor).not.toHaveBeenCalled();

  const f = setup({ disableSecondFactor });

  await f.directory.load();
  expect(await f.directory.disableSecondFactor(bia)).toBe(true);
  expect(disableSecondFactor).toHaveBeenCalledExactlyOnceWith('user-2');
  expect(f.directory.users()[1]!.secondFactor).toBe(false);
  expect(f.directory.status()).toBe('users.secondFactorDisabled');

  // Nothing to turn off, and the own account uses the account screen.
  expect(await f.directory.disableSecondFactor({ ...bia, secondFactor: false })).toBe(false);
  expect(await f.directory.disableSecondFactor({ ...ana, secondFactor: true })).toBe(false);
  expect(f.confirmation.ask).toHaveBeenCalledOnce();
});

it('shows a second factor turned off elsewhere as off', async () => {
  const f = setup({
    disableSecondFactor: async () => Promise.reject(new HttpErrorResponse({ status: 409, error: { code: 'SECOND_FACTOR_NOT_ACTIVE' } })),
  });

  await f.directory.load();
  expect(await f.directory.disableSecondFactor(bia)).toBe(false);
  expect(f.directory.error()).toBe('accountErrors.SECOND_FACTOR_NOT_ACTIVE');
  expect(f.directory.users()[1]!.secondFactor).toBe(false);
});

it('marks accounts with the second factor and offers the action by keyboard', () => {
  const template = readFileSync(new URL('../users-page/users-page.html', import.meta.url), 'utf8');

  expect(template).toContain('@if (user.secondFactor) {');
  expect(template).toContain("'users.secondFactor.active' | translate");
  expect(template).toContain('@if (user.secondFactor && !self) {');
  expect(template).toContain('(click)="directory.disableSecondFactor(user)"');
  expect(template).toContain('[attr.aria-label]="\'users.secondFactor.disableNamed\' | translate: { username: user.username }"');
});
