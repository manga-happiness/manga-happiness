import { HttpErrorResponse } from '@angular/common/http';
import { Injectable, inject, signal } from '@angular/core';
import { Router } from '@angular/router';
import { AuthApi } from '../../../core/api/auth-api.js';
import { validPassword, validUsername } from '../../../core/api/auth.models.js';
import { errorMessage } from '../../../core/api/api-errors.js';
import { AuthSession, LOGIN_PATH } from '../../../core/auth/auth-session.js';

/** A translated message: its key and interpolation parameters. */
export interface Message {
  key: string;
  params?: Record<string, unknown>;
}

/** Field errors of the sign-in forms, as translation keys. */
export interface FieldErrors {
  username?: string;
  password?: string;
  /** The setup's repeated password, checked only in the interface. */
  confirmation?: string;
}

/** Translated message of a failed sign-in or setup; throttling carries the remaining wait. */
export function failureMessage(error: unknown): Message {
  if (error instanceof HttpErrorResponse) {
    const body: unknown = error.error;

    if (
      body &&
      typeof body === 'object' &&
      'code' in body &&
      body.code === 'TOO_MANY_ATTEMPTS' &&
      'retryAfterSeconds' in body &&
      typeof body.retryAfterSeconds === 'number'
    ) {
      return {
        key: 'accountErrors.TOO_MANY_ATTEMPTS',
        params: { seconds: body.retryAfterSeconds },
      };
    }
  }

  return { key: errorMessage(error) };
}

function code(error: unknown) {
  const body: unknown = error instanceof HttpErrorResponse ? error.error : undefined;

  return body && typeof body === 'object' && 'code' in body ? body.code : undefined;
}

/**
 * Sign-in and first-run setup forms. Only the minimum password length and a matching
 * confirmation (checked here, never sent) block the setup; the strength meter is informative. After success the requested internal screen is shown, or the
 * library. One operation runs at a time and only the latest one publishes its outcome.
 */
@Injectable()
export class SignIn {
  private readonly api = inject(AuthApi);
  private readonly auth = inject(AuthSession);
  private readonly router = inject(Router);
  private readonly busyState = signal(false);
  private readonly errorState = signal<Message | null>(null);
  private readonly fieldErrorState = signal<FieldErrors>({});
  private operation = 0;

  readonly busy = this.busyState.asReadonly();
  readonly error = this.errorState.asReadonly();
  readonly fieldErrors = this.fieldErrorState.asReadonly();

  async login(username: string, password: string) {
    const errors: FieldErrors = {};

    if (!username.trim()) {
      errors.username = 'auth.usernameRequired';
    }

    if (!password) {
      errors.password = 'auth.passwordRequired';
    }

    await this.run(errors, () => this.api.login(username, password));
  }

  async setup(username: string, password: string, confirmation: string) {
    const errors: FieldErrors = {};

    if (!validUsername(username)) {
      errors.username = 'auth.usernameInvalid';
    }

    if (!validPassword(password)) {
      errors.password = 'password.tooShort';
    }

    if (password !== confirmation) {
      errors.confirmation = 'password.mismatch';
    }

    await this.run(errors, () => this.api.setup(username, password));
  }

  private async run(errors: FieldErrors, action: () => ReturnType<AuthApi['login']>) {
    if (this.busyState()) {
      return;
    }

    this.fieldErrorState.set(errors);
    this.errorState.set(null);

    if (Object.values(errors).some(Boolean)) {
      return;
    }

    const operation = ++this.operation;

    this.busyState.set(true);

    try {
      const user = await action();

      if (operation !== this.operation) {
        return;
      }

      this.auth.signedIn(user);
      await this.router.navigateByUrl(this.auth.takeReturnUrl(), { replaceUrl: true });
    } catch (error) {
      if (operation !== this.operation) {
        return;
      }

      this.errorState.set(failureMessage(error));

      if (code(error) === 'SETUP_ALREADY_COMPLETED') {
        await this.auth.recheck();

        if (operation !== this.operation) {
          return;
        }

        await this.router.navigateByUrl(`/${LOGIN_PATH}`, { replaceUrl: true });
      }
    } finally {
      if (operation === this.operation) {
        this.busyState.set(false);
      }
    }
  }
}
