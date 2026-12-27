import { Injectable, computed, inject, signal } from '@angular/core';
import type { OnDestroy } from '@angular/core';
import { AccountSecurityApi } from '../../../core/api/account-security-api.js';
import type { SecondFactorSetup, SecondFactorStatus } from '../../../core/api/account-security.models.js';
import { FEW_RECOVERY_CODES, appCode } from '../../../core/api/auth.models.js';
import type { SecondFactorProof } from '../../../core/api/auth.models.js';
import { errorCode, errorMessage, failureMessage } from '../../../core/api/api-errors.js';
import type { TranslatedMessage } from '../../../core/api/api-errors.js';
import { ActiveSessions } from './active-sessions.js';
import { qrCodeDataUrl } from './qr-code.js';

/**
 * The step of the second-factor section: its status, the activation (current password, then the
 * QR code and a code of the app), the recovery codes shown once, new recovery codes and turning it off.
 */
export type SecondFactorFlow = 'idle' | 'setup-password' | 'setup-code' | 'codes' | 'regenerate' | 'disable';

/** Field errors of the open form, as translation keys. */
export interface SecondFactorFieldErrors {
  password?: string | undefined;
  code?: string | undefined;
}

/** A setup waiting for its first code, with the QR code of its URI. */
export interface PendingSecondFactor extends SecondFactorSetup {
  qrCode: string;
}

/**
 * The signed-in user's own second factor on the account screen. The secret, its `otpauth://` URI
 * and the recovery codes live only in this screen's state, are never logged, and are forgotten as
 * soon as their step is left (cancel, done, another flow or leaving the screen). Activating ends the
 * account's other sessions, so the session list is read again.
 */
@Injectable()
export class AccountSecondFactor implements OnDestroy {
  private readonly api = inject(AccountSecurityApi);
  private readonly sessions = inject(ActiveSessions, { optional: true });
  private readonly statusState = signal<SecondFactorStatus | null>(null);
  private readonly loadErrorState = signal('');
  private readonly flowState = signal<SecondFactorFlow>('idle');
  private readonly setupState = signal<PendingSecondFactor | null>(null);
  private readonly codesState = signal<readonly string[] | null>(null);
  private readonly busyState = signal(false);
  private readonly errorState = signal<TranslatedMessage | null>(null);
  private readonly fieldErrorState = signal<SecondFactorFieldErrors>({});
  private readonly noticeState = signal('');
  private operation = 0;
  private query = 0;

  readonly status = this.statusState.asReadonly();
  readonly loadError = this.loadErrorState.asReadonly();
  readonly flow = this.flowState.asReadonly();
  /** The pending setup while its code is asked. */
  readonly setup = this.setupState.asReadonly();
  /** Recovery codes just created, until the user says they stored them. */
  readonly codes = this.codesState.asReadonly();
  readonly busy = this.busyState.asReadonly();
  readonly error = this.errorState.asReadonly();
  readonly fieldErrors = this.fieldErrorState.asReadonly();
  /** Translation key of the last completed change. */
  readonly notice = this.noticeState.asReadonly();
  readonly fewCodesLeft = computed(() => {
    const status = this.statusState();

    return !!status?.active && status.recoveryCodesLeft <= FEW_RECOVERY_CODES;
  });

  async load() {
    const query = ++this.query;

    try {
      const status = await this.api.secondFactor();

      if (query === this.query) {
        this.statusState.set(status);
        this.loadErrorState.set('');
      }
    } catch (error) {
      if (query === this.query) {
        this.loadErrorState.set(errorMessage(error));
      }
    }
  }

  /** Opens a flow; whatever another one showed is forgotten. */
  open(flow: 'setup-password' | 'regenerate' | 'disable') {
    this.reset();
    this.flowState.set(flow);
  }

  /** Leaves the open flow, forgetting a pending secret or codes. */
  cancel() {
    this.reset();
    this.flowState.set('idle');
  }

  /** The recovery codes were stored: they are not shown again. */
  finish() {
    this.cancel();
  }

  /** First step of the activation: the current password creates a pending secret. */
  startSetup(currentPassword: string) {
    return this.run({ password: currentPassword ? undefined : 'auth.passwordRequired' }, async () => {
      const setup = await this.api.startSetup(currentPassword);

      return () => {
        this.setupState.set({ ...setup, qrCode: qrCodeDataUrl(setup.uri) });
        this.flowState.set('setup-code');
      };
    });
  }

  /** Completes the activation with a code of the app; the recovery codes come back once. */
  confirm(value: string) {
    const code = appCode(value);

    return this.run({ code: code ? undefined : 'secondFactor.codeInvalid' }, async () => {
      const { codes } = await this.api.confirm(code ?? '');

      return () => {
        this.showCodes(codes, 'account.secondFactor.enabled');
        // Activating ended the account's other sessions.
        void this.sessions?.load();
      };
    });
  }

  /** Replaces every recovery code; the previous ones stop working. */
  regenerate(currentPassword: string, value: string) {
    const code = appCode(value);

    return this.run(
      { password: currentPassword ? undefined : 'auth.passwordRequired', code: code ? undefined : 'secondFactor.codeInvalid' },
      async () => {
        const { codes } = await this.api.regenerateRecoveryCodes(currentPassword, code ?? '');

        return () => this.showCodes(codes, 'account.secondFactor.regenerated');
      },
    );
  }

  /** Turns the second factor off with the password and a code of the app or a recovery code. */
  disable(currentPassword: string, value: string, recovery: boolean) {
    const code = recovery ? value.trim() : appCode(value);
    const proof: SecondFactorProof = recovery ? { recoveryCode: code ?? '' } : { code: code ?? '' };

    return this.run(
      {
        password: currentPassword ? undefined : 'auth.passwordRequired',
        code: code ? undefined : recovery ? 'secondFactor.recoveryRequired' : 'secondFactor.codeInvalid',
      },
      async () => {
        await this.api.disable(currentPassword, proof);

        return () => {
          this.statusState.set({ active: false, recoveryCodesLeft: 0 });
          this.flowState.set('idle');
          this.noticeState.set('account.secondFactor.disabled');
        };
      },
    );
  }

  ngOnDestroy() {
    this.reset();
  }

  private showCodes(codes: readonly string[], notice: string) {
    this.setupState.set(null);
    this.codesState.set(codes);
    this.statusState.set({ active: true, recoveryCodesLeft: codes.length });
    this.flowState.set('codes');
    this.noticeState.set(notice);
  }

  private reset() {
    ++this.operation;
    this.busyState.set(false);
    this.setupState.set(null);
    this.codesState.set(null);
    this.errorState.set(null);
    this.fieldErrorState.set({});
    this.noticeState.set('');
  }

  /** Runs one request of the open flow; resolves true when it succeeded. */
  private async run(errors: SecondFactorFieldErrors, action: () => Promise<() => void>): Promise<boolean> {
    if (this.busyState()) {
      return false;
    }

    this.fieldErrorState.set(errors);
    this.errorState.set(null);
    this.noticeState.set('');

    if (Object.values(errors).some(Boolean)) {
      return false;
    }

    const operation = ++this.operation;

    this.busyState.set(true);

    try {
      const done = await action();

      if (operation !== this.operation) {
        return false;
      }

      done();

      return true;
    } catch (error) {
      if (operation === this.operation) {
        this.fail(error);
      }

      return false;
    } finally {
      if (operation === this.operation) {
        this.busyState.set(false);
      }
    }
  }

  private fail(error: unknown) {
    const code = errorCode(error);
    const key = errorMessage(error);

    if (code === 'CURRENT_PASSWORD_INVALID') {
      this.fieldErrorState.set({ password: key });
    } else if (code === 'INVALID_SECOND_FACTOR') {
      this.fieldErrorState.set({ code: key });
    } else if (code === 'SECOND_FACTOR_SETUP_EXPIRED') {
      // The pending secret was discarded: the activation starts again from the password.
      this.setupState.set(null);
      this.flowState.set('setup-password');
      this.errorState.set({ key });
    } else if (code === 'SECOND_FACTOR_ACTIVE' || code === 'SECOND_FACTOR_NOT_ACTIVE') {
      // Changed elsewhere: the section follows the server.
      this.setupState.set(null);
      this.flowState.set('idle');
      this.errorState.set({ key });
      void this.load();
    } else {
      this.errorState.set(failureMessage(error));
    }
  }
}
