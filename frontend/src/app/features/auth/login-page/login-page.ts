import { LucideLibraryBig, LucideLoaderCircle } from '@lucide/angular';
import { DOCUMENT } from '@angular/common';
import { Component, Injector, afterNextRender, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { PasswordField } from '../../../shared/ui/password-field/password-field.js';
import { SignIn } from '../data-access/sign-in.js';

/**
 * Sign-in; accounts are created only by administrators, so no registration is offered. An account
 * with a second factor asks for a code after the password, or one of its recovery codes.
 */
@Component({
  selector: 'app-login-page',
  imports: [LucideLibraryBig, LucideLoaderCircle, FormsModule, TranslatePipe, ButtonModule, PasswordField],
  providers: [SignIn],
  templateUrl: './login-page.html',
  styleUrl: './login-page.scss',
})
export class LoginPage {
  protected readonly form = inject(SignIn);
  private readonly document = inject(DOCUMENT);
  private readonly injector = inject(Injector);
  protected readonly username = signal('');
  protected readonly password = signal('');
  protected readonly code = signal('');

  protected async submit() {
    await this.form.login(this.username(), this.password());

    if (this.form.step() === 'second-factor') {
      // The pending sign-in is bound to its cookie; the password is no longer needed here.
      this.password.set('');
      this.code.set('');
      this.focus('login-code');
    }
  }

  protected async verify() {
    await this.form.verify(this.code());

    if (this.form.step() === 'password') {
      this.code.set('');
      this.focus('login-password');
    }
  }

  protected toggleRecovery() {
    this.code.set('');
    this.form.useRecoveryCode(!this.form.recovery());
    this.focus('login-code');
  }

  protected back() {
    this.form.backToPassword();
    this.code.set('');
    this.focus('login-password');
  }

  private focus(id: string) {
    afterNextRender(() => this.document.getElementById(id)?.focus(), { injector: this.injector });
  }
}
