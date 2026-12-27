import { LucideLoaderCircle, LucideShieldCheck } from '@lucide/angular';
import { Component, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import type { Role } from '../../../core/api/auth.models.js';
import { ROLES, validPassword, validUsername } from '../../../core/api/auth.models.js';
import type { ManagedUser } from '../../../core/api/users.models.js';
import { AuthSession } from '../../../core/auth/auth-session.js';
import { UiDate } from '../../../shared/presentation/ui-date.js';
import { PasswordField } from '../../../shared/ui/password-field/password-field.js';
import { UserDirectory } from '../data-access/user-directory.js';

/** Administrators list, create, change, disable, reset and remove users, and turn off another account's second factor. */
@Component({
  selector: 'app-users-page',
  imports: [LucideLoaderCircle, LucideShieldCheck, FormsModule, TranslatePipe, ButtonModule, PasswordField, UiDate],
  providers: [UserDirectory],
  templateUrl: './users-page.html',
  styleUrl: './users-page.scss',
})
export class UsersPage {
  protected readonly directory = inject(UserDirectory);
  protected readonly auth = inject(AuthSession);
  protected readonly roles = ROLES;
  protected readonly username = signal('');
  protected readonly password = signal('');
  protected readonly confirmation = signal('');
  /** A typed confirmation that differs from the password, shown while typing. */
  protected readonly mismatch = computed(() => this.confirmation() !== '' && this.confirmation() !== this.password());
  /** Creating a user is offered only for a valid form. */
  protected readonly valid = computed(
    () => validUsername(this.username()) && validPassword(this.password()) && this.password() === this.confirmation(),
  );
  protected readonly role = signal<Role>('reader');
  /** User whose password reset form is open. */
  protected readonly resetting = signal<string | null>(null);
  protected readonly resetPassword = signal('');

  constructor() {
    void this.directory.load();
  }

  protected async create() {
    if (await this.directory.create(this.username(), this.password(), this.confirmation(), this.role())) {
      this.username.set('');
      this.password.set('');
      this.confirmation.set('');
      this.role.set('reader');
    }
  }

  protected changeRole(user: ManagedUser, select: HTMLSelectElement) {
    void this.directory.changeRole(user, select.value as Role).then(() => {
      select.value = this.directory.users().find((u) => u.id === user.id)?.role ?? user.role;
    });
  }

  protected openReset(user: ManagedUser) {
    this.resetPassword.set('');
    this.resetting.set(this.resetting() === user.id ? null : user.id);
  }

  protected async reset(user: ManagedUser) {
    if (await this.directory.resetPassword(user, this.resetPassword())) {
      this.resetting.set(null);
      this.resetPassword.set('');
    }
  }
}
