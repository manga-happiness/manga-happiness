import { LucideLoaderCircle } from '@lucide/angular';
import { Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { AuthSession } from '../../../core/auth/auth-session.js';
import { PasswordField } from '../../../shared/ui/password-field/password-field.js';
import { ActiveSessionsSection } from '../active-sessions-section/active-sessions-section.js';
import { AccountSecondFactor } from '../data-access/account-second-factor.js';
import { ActiveSessions } from '../data-access/active-sessions.js';
import { PasswordChange } from '../data-access/password-change.js';
import { SecondFactorSection } from '../second-factor-section/second-factor-section.js';

/**
 * The signed-in user's own account, in sections: the password, the second factor and the active
 * sessions. Every change is a direct operation with its own button. The language is on the
 * Preferências screen.
 */
@Component({
  selector: 'app-account-page',
  imports: [LucideLoaderCircle, FormsModule, TranslatePipe, ButtonModule, PasswordField, SecondFactorSection, ActiveSessionsSection],
  providers: [PasswordChange, ActiveSessions, AccountSecondFactor],
  templateUrl: './account-page.html',
  styleUrl: './account-page.scss',
})
export class AccountPage {
  protected readonly auth = inject(AuthSession);
  protected readonly password = inject(PasswordChange);
  private readonly sessions = inject(ActiveSessions);
  protected readonly currentPassword = signal('');
  protected readonly newPassword = signal('');

  protected async changePassword() {
    if (await this.password.change(this.currentPassword(), this.newPassword())) {
      this.currentPassword.set('');
      this.newPassword.set('');
      // A new password ends the other sessions.
      void this.sessions.load();
    }
  }
}
