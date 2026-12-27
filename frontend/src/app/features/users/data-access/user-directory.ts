import { DestroyRef, Injectable, computed, inject, signal } from '@angular/core';
import { UsersApi } from '../../../core/api/users-api.js';
import type { Role } from '../../../core/api/auth.models.js';
import { validPassword, validUsername } from '../../../core/api/auth.models.js';
import type { ManagedUser } from '../../../core/api/users.models.js';
import { errorCode, errorMessage } from '../../../core/api/api-errors.js';
import { AuthSession } from '../../../core/auth/auth-session.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';

export interface CreationErrors {
  username?: string;
  password?: string;
  /** The repeated password, checked only in the interface. */
  confirmation?: string;
}

/**
 * Administrator user management for the users page. Every change is confirmed by the server
 * (which keeps an enabled administrator); disabling, removing and turning off another account's
 * second factor ask for confirmation first. A change to the signed-in user's own account reads
 * their role again.
 */
@Injectable()
export class UserDirectory {
  private readonly api = inject(UsersApi);
  private readonly auth = inject(AuthSession);
  private readonly confirmation = inject(Confirmation);
  private readonly destroyRef = inject(DestroyRef);
  private readonly usersState = signal<ManagedUser[]>([]);
  private readonly loadedState = signal(false);
  private readonly loadErrorState = signal('');
  private readonly busyState = signal<string | null>(null);
  private readonly errorState = signal('');
  private readonly statusState = signal('');
  private readonly creationErrorState = signal<CreationErrors>({});
  private readonly resetErrorState = signal('');
  private query = 0;

  readonly users = this.usersState.asReadonly();
  readonly loaded = this.loadedState.asReadonly();
  readonly loadError = this.loadErrorState.asReadonly();
  /** Id of the user being changed, or `new` while creating. */
  readonly busy = this.busyState.asReadonly();
  /** Translation key of the last failed change. */
  readonly error = this.errorState.asReadonly();
  /** Translation key of the last successful change. */
  readonly status = this.statusState.asReadonly();
  readonly creationErrors = this.creationErrorState.asReadonly();
  /**
   * Id of the only enabled administrator, who can be neither removed, disabled nor demoted (the
   * server enforces the same rule); null while there are several.
   */
  readonly lastAdministrator = computed(() => {
    const admins = this.usersState().filter((u) => u.role === 'admin' && !u.disabled);

    return admins.length === 1 ? (admins[0]?.id ?? null) : null;
  });
  readonly resetError = this.resetErrorState.asReadonly();

  async load() {
    const query = ++this.query;

    try {
      const users = await this.api.list();

      if (query !== this.query) {
        return;
      }

      this.usersState.set(users);
      this.loadedState.set(true);
      this.loadErrorState.set('');
    } catch (error) {
      if (query === this.query) {
        this.loadErrorState.set(errorMessage(error));
      }
    }
  }

  /** Resolves true when the user was created. */
  async create(username: string, password: string, confirmation: string, role: Role): Promise<boolean> {
    const errors: CreationErrors = {};

    if (!validUsername(username)) {
      errors.username = 'auth.usernameInvalid';
    }

    if (!validPassword(password)) {
      errors.password = 'password.tooShort';
    }

    if (password !== confirmation) {
      errors.confirmation = 'password.mismatch';
    }

    this.creationErrorState.set(errors);

    if (Object.values(errors).some(Boolean)) {
      return false;
    }

    return this.change('new', 'users.created', async () => {
      const created = await this.api.create(username, password, role);

      this.usersState.update((users) => [...users, created]);
    });
  }

  changeRole(user: ManagedUser, role: Role) {
    if (user.role === role) {
      return Promise.resolve(false);
    }

    return this.change(user.id, 'users.roleChanged', async () => this.replace(await this.api.changeRole(user.id, role)));
  }

  async setDisabled(user: ManagedUser, disabled: boolean) {
    if (disabled && user.id === this.lastAdministrator()) {
      return false;
    }

    if (disabled) {
      const accepted = await this.confirmation.ask(
        {
          header: 'users.disableConfirm.header',
          message: 'users.disableConfirm.message',
          params: { username: user.username },
          accept: 'users.disableConfirm.accept',
          reject: 'common.cancel',
          destructive: true,
        },
        this.destroyRef,
      );

      if (!accepted) {
        return false;
      }
    }

    return this.change(user.id, disabled ? 'users.disabled' : 'users.enabled', async () =>
      this.replace(await this.api.setDisabled(user.id, disabled)),
    );
  }

  /** Resolves true when the password was replaced; the user's sessions end. */
  async resetPassword(user: ManagedUser, password: string): Promise<boolean> {
    this.resetErrorState.set(validPassword(password) ? '' : 'password.tooShort');

    if (this.resetErrorState()) {
      return false;
    }

    return this.change(user.id, 'users.passwordReset', () => this.api.resetPassword(user.id, password));
  }

  /**
   * Turns off another account's second factor (a lost phone): it signs in with the password only,
   * its sessions end and its known devices are forgotten. The own account uses the account screen.
   */
  async disableSecondFactor(user: ManagedUser) {
    if (!user.secondFactor || user.id === this.auth.currentUser()?.id) {
      return false;
    }

    const accepted = await this.confirmation.ask(
      {
        header: 'users.secondFactorConfirm.header',
        message: 'users.secondFactorConfirm.message',
        params: { username: user.username },
        accept: 'users.secondFactorConfirm.accept',
        reject: 'common.cancel',
        destructive: true,
      },
      this.destroyRef,
    );

    if (!accepted) {
      return false;
    }

    const turnedOff = () => this.usersState.update((users) => users.map((u) => (u.id === user.id ? { ...u, secondFactor: false } : u)));

    return this.change(user.id, 'users.secondFactorDisabled', async () => {
      try {
        await this.api.disableSecondFactor(user.id);
      } catch (error) {
        if (errorCode(error) === 'SECOND_FACTOR_NOT_ACTIVE') {
          turnedOff();
        }

        throw error;
      }

      turnedOff();
    });
  }

  async remove(user: ManagedUser) {
    if (user.id === this.lastAdministrator()) {
      return false;
    }

    const accepted = await this.confirmation.ask(
      {
        header: 'users.removeConfirm.header',
        message: 'users.removeConfirm.message',
        params: { username: user.username },
        accept: 'users.removeConfirm.accept',
        reject: 'common.cancel',
        destructive: true,
      },
      this.destroyRef,
    );

    if (!accepted) {
      return false;
    }

    return this.change(user.id, 'users.removed', async () => {
      await this.api.remove(user.id);
      this.usersState.update((users) => users.filter((u) => u.id !== user.id));
    });
  }

  private replace(user: ManagedUser) {
    this.usersState.update((users) => users.map((u) => (u.id === user.id ? user : u)));
  }

  private async change(id: string, success: string, operation: () => Promise<unknown>) {
    if (this.busyState()) {
      return false;
    }

    this.busyState.set(id);
    this.errorState.set('');
    this.statusState.set('');

    try {
      await operation();
      this.statusState.set(success);

      if (id === this.auth.currentUser()?.id) {
        await this.auth.refresh();
      }

      return true;
    } catch (error) {
      this.errorState.set(errorMessage(error));

      return false;
    } finally {
      this.busyState.set(null);
    }
  }
}
