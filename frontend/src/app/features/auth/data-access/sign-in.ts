import { Injectable, inject, signal } from '@angular/core';
import { Router } from '@angular/router';
import { AuthApi } from '../../../core/api/auth-api.js';
import type { CurrentUser, SecondFactorSignIn, SignInResult } from '../../../core/api/auth.models.js';
import { FEW_RECOVERY_CODES, appCode, needsSecondFactor, validPassword, validUsername } from '../../../core/api/auth.models.js';
import { errorCode, failureMessage } from '../../../core/api/api-errors.js';
import type { TranslatedMessage } from '../../../core/api/api-errors.js';
import { AuthSession, LOGIN_PATH } from '../../../core/auth/auth-session.js';

/** Field errors of the sign-in forms, as translation keys. */
export interface FieldErrors {
  username?: string;
  password?: string;
  /** The setup's repeated password, checked only in the interface. */
  confirmation?: string;
  /** The code of the second step (of the app or a recovery code). */
  code?: string;
}

/** The password comes first; an account with a second factor then asks for a code. */
export type SignInStep = 'password' | 'second-factor';

/**
 * Sign-in and first-run setup forms. Only the minimum password length and a matching
 * confirmation (checked here, never sent) block the setup; the strength meter is informative.
 * A correct password of an account with a second factor leads to the code step, where a code of
 * the authenticator app or a recovery code completes the sign-in; a step that ended (expired or
 * too many wrong codes) returns to the password. After success the requested internal screen is
 * shown, or the library, with a notice when few recovery codes remain. One operation runs at a
 * time and only the latest one publishes its outcome.
 */
@Injectable()
export class SignIn {
  private readonly api = inject(AuthApi);
  private readonly auth = inject(AuthSession);
  private readonly router = inject(Router);
  private readonly busyState = signal(false);
  private readonly errorState = signal<TranslatedMessage | null>(null);
  private readonly fieldErrorState = signal<FieldErrors>({});
  private readonly stepState = signal<SignInStep>('password');
  private readonly recoveryState = signal(false);
  private operation = 0;

  readonly busy = this.busyState.asReadonly();
  readonly error = this.errorState.asReadonly();
  readonly fieldErrors = this.fieldErrorState.asReadonly();
  readonly step = this.stepState.asReadonly();
  /** The code step takes a recovery code instead of a code of the app. */
  readonly recovery = this.recoveryState.asReadonly();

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

  /** Completes the code step with a code of the app, or a recovery code while `recovery` is on. */
  async verify(value: string) {
    const recovery = this.recoveryState();
    const code = recovery ? value.trim() : appCode(value);
    const errors: FieldErrors = {};

    if (!code) {
      errors.code = recovery ? 'secondFactor.recoveryRequired' : 'secondFactor.codeInvalid';
    }

    await this.run(errors, () => this.api.completeSecondFactor(recovery ? { recoveryCode: code! } : { code: code! }));
  }

  /** Switches the code step between the app and a recovery code. */
  useRecoveryCode(recovery: boolean) {
    this.recoveryState.set(recovery);
    this.fieldErrorState.set({});
    this.errorState.set(null);
  }

  /** Leaves the code step; the password is asked again. */
  backToPassword() {
    ++this.operation;
    this.busyState.set(false);
    this.stepState.set('password');
    this.recoveryState.set(false);
    this.fieldErrorState.set({});
    this.errorState.set(null);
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

  private async run(errors: FieldErrors, action: () => Promise<SignInResult | SecondFactorSignIn>) {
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
      const result = await action();

      if (operation !== this.operation) {
        return;
      }

      if ('user' in result) {
        await this.signedIn(result.user, result.recoveryCodesLeft);
      } else if (needsSecondFactor(result)) {
        this.recoveryState.set(false);
        this.stepState.set('second-factor');
      } else {
        await this.signedIn(result, null);
      }
    } catch (error) {
      if (operation !== this.operation) {
        return;
      }

      const code = errorCode(error);

      if (code === 'INVALID_SECOND_FACTOR' && this.stepState() === 'second-factor') {
        this.fieldErrorState.set({ code: 'accountErrors.INVALID_SECOND_FACTOR' });

        return;
      }

      if (code === 'INVALID_CREDENTIALS' && this.stepState() === 'second-factor') {
        // The code step expired or took too many wrong codes: the password is asked again.
        this.stepState.set('password');
        this.recoveryState.set(false);
        this.errorState.set({ key: 'auth.secondFactor.expired' });

        return;
      }

      this.errorState.set(failureMessage(error));

      if (code === 'SETUP_ALREADY_COMPLETED') {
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

  private async signedIn(user: CurrentUser, recoveryCodesLeft: number | null | undefined) {
    this.auth.signedIn(user);

    if (typeof recoveryCodesLeft === 'number' && recoveryCodesLeft <= FEW_RECOVERY_CODES) {
      // Shown on the screen that follows the sign-in.
      this.auth.showNotice('auth.secondFactor.fewCodesLeft', { count: recoveryCodesLeft });
    }

    await this.router.navigateByUrl(this.auth.takeReturnUrl(), { replaceUrl: true });
  }
}
