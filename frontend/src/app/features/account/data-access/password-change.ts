import { Injectable, inject, signal } from '@angular/core';
import { AuthApi } from '../../../core/api/auth-api.js';
import { validPassword } from '../../../core/api/auth.models.js';
import { errorMessage } from '../../../core/api/api-errors.js';

/**
 * Changing the signed-in user's own password: the current password is required, the new one
 * only needs the minimum length. The session it is changed from continues; others end.
 */
@Injectable()
export class PasswordChange {
  private readonly api = inject(AuthApi);
  private readonly busyState = signal(false);
  private readonly errorState = signal('');
  private readonly currentErrorState = signal('');
  private readonly newErrorState = signal('');
  private readonly changedState = signal(false);
  private operation = 0;

  readonly busy = this.busyState.asReadonly();
  /** Translation key of a failed request. */
  readonly error = this.errorState.asReadonly();
  readonly currentError = this.currentErrorState.asReadonly();
  readonly newError = this.newErrorState.asReadonly();
  readonly changed = this.changedState.asReadonly();

  /** Resolves true when the password was changed. */
  async change(currentPassword: string, newPassword: string): Promise<boolean> {
    if (this.busyState()) {
      return false;
    }

    this.changedState.set(false);
    this.errorState.set('');
    this.currentErrorState.set(currentPassword ? '' : 'auth.passwordRequired');
    this.newErrorState.set(validPassword(newPassword) ? '' : 'password.tooShort');

    if (this.currentErrorState() || this.newErrorState()) {
      return false;
    }

    const operation = ++this.operation;

    this.busyState.set(true);

    try {
      await this.api.changePassword(currentPassword, newPassword);

      if (operation !== this.operation) {
        return false;
      }

      this.changedState.set(true);

      return true;
    } catch (error) {
      if (operation === this.operation) {
        const key = errorMessage(error);

        if (key === 'accountErrors.CURRENT_PASSWORD_INVALID') {
          this.currentErrorState.set(key);
        } else {
          this.errorState.set(key);
        }
      }

      return false;
    } finally {
      if (operation === this.operation) {
        this.busyState.set(false);
      }
    }
  }
}
