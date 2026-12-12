import { LucideLoaderCircle } from '@lucide/angular';
import { Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { AuthSession } from '../../../core/auth/auth-session.js';
import { PasswordField } from '../../../shared/ui/password-field/password-field.js';
import { PasswordChange } from '../data-access/password-change.js';

/** The signed-in user's own account: their password. The language is on the Preferências screen. */
@Component({
  selector: 'app-account-page',
  imports: [LucideLoaderCircle, FormsModule, TranslatePipe, ButtonModule, PasswordField],
  providers: [PasswordChange],
  templateUrl: './account-page.html',
  styleUrl: './account-page.scss',
})
export class AccountPage {
  protected readonly auth = inject(AuthSession);
  protected readonly password = inject(PasswordChange);
  protected readonly currentPassword = signal('');
  protected readonly newPassword = signal('');

  protected async changePassword() {
    if (await this.password.change(this.currentPassword(), this.newPassword())) {
      this.currentPassword.set('');
      this.newPassword.set('');
    }
  }
}
