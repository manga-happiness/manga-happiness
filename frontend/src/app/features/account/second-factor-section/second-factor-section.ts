import {
  LucideCheck,
  LucideCopy,
  LucideDownload,
  LucideLoaderCircle,
  LucideShieldCheck,
  LucideShieldOff,
  LucideTriangleAlert,
} from '@lucide/angular';
import { DOCUMENT } from '@angular/common';
import { Component, Injector, afterNextRender, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { AuthSession } from '../../../core/auth/auth-session.js';
import { UiDate } from '../../../shared/presentation/ui-date.js';
import { PasswordField } from '../../../shared/ui/password-field/password-field.js';
import { AccountSecondFactor } from '../data-access/account-second-factor.js';

/**
 * The **Autenticação em duas etapas** section of the account screen: its status and, as direct
 * operations with their own buttons, the activation (current password, then the QR code, the
 * secret and an `otpauth://` link, then a code of the app), the recovery codes shown once with copy
 * and download, new recovery codes and turning it off. Typed passwords and codes are cleared when a
 * flow is left.
 */
@Component({
  selector: 'app-second-factor-section',
  imports: [
    LucideCheck,
    LucideCopy,
    LucideDownload,
    LucideLoaderCircle,
    LucideShieldCheck,
    LucideShieldOff,
    LucideTriangleAlert,
    FormsModule,
    TranslatePipe,
    ButtonModule,
    PasswordField,
    UiDate,
  ],
  templateUrl: './second-factor-section.html',
  styleUrl: './second-factor-section.scss',
})
export class SecondFactorSection {
  protected readonly factor = inject(AccountSecondFactor);
  private readonly auth = inject(AuthSession);
  private readonly document = inject(DOCUMENT);
  private readonly injector = inject(Injector);
  protected readonly password = signal('');
  protected readonly code = signal('');
  /** Turning off with a recovery code instead of a code of the app. */
  protected readonly recovery = signal(false);
  protected readonly copied = signal(false);
  /** The recovery codes as a text file, one per line. */
  protected readonly codesFile = computed(() => {
    const codes = this.factor.codes();

    return codes ? `data:text/plain;charset=utf-8,${encodeURIComponent(`${codes.join('\r\n')}\r\n`)}` : null;
  });
  protected readonly codesFileName = computed(() => {
    const username = this.auth.currentUser()?.username;

    return username ? `manga-happiness-recovery-codes-${username}.txt` : 'manga-happiness-recovery-codes.txt';
  });

  constructor() {
    void this.factor.load();
  }

  /** The secret in groups of four characters, easier to type into an app. */
  protected grouped(secret: string) {
    return secret.match(/.{1,4}/g)?.join(' ') ?? secret;
  }

  protected open(flow: 'setup-password' | 'regenerate' | 'disable') {
    this.clearInputs();
    this.factor.open(flow);
    this.focus(flow === 'setup-password' ? 'second-factor-setup-password' : `second-factor-${flow}-password`);
  }

  protected cancel() {
    this.clearInputs();
    this.factor.cancel();
    this.focus('second-factor-title');
  }

  protected finish() {
    this.copied.set(false);
    this.factor.finish();
    this.focus('second-factor-title');
  }

  protected async startSetup() {
    if (await this.factor.startSetup(this.password())) {
      this.clearInputs();
      this.focus('second-factor-setup-code');
    }
  }

  protected async confirm() {
    if (await this.factor.confirm(this.code())) {
      this.clearInputs();
      this.focus('second-factor-codes');
    } else if (this.factor.flow() === 'setup-password') {
      this.clearInputs();
      this.focus('second-factor-setup-password');
    }
  }

  protected async regenerate() {
    if (await this.factor.regenerate(this.password(), this.code())) {
      this.clearInputs();
      this.focus('second-factor-codes');
    }
  }

  protected async disable() {
    if (await this.factor.disable(this.password(), this.code(), this.recovery())) {
      this.clearInputs();
      this.focus('second-factor-title');
    }
  }

  protected toggleRecovery() {
    this.code.set('');
    this.recovery.set(!this.recovery());
    this.focus('second-factor-disable-code');
  }

  protected async copy(codes: readonly string[]) {
    try {
      await this.document.defaultView?.navigator.clipboard.writeText(codes.join('\n'));
      this.copied.set(true);
    } catch {
      this.copied.set(false);
    }
  }

  private clearInputs() {
    this.password.set('');
    this.code.set('');
    this.recovery.set(false);
  }

  private focus(id: string) {
    afterNextRender(() => this.document.getElementById(id)?.focus(), { injector: this.injector });
  }
}
