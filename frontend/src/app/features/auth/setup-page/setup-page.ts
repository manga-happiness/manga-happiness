import { LucideLibraryBig, LucideLoaderCircle } from '@lucide/angular';
import { Component, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { validPassword, validUsername } from '../../../core/api/auth.models.js';
import { PasswordField } from '../../../shared/ui/password-field/password-field.js';
import { SignIn } from '../data-access/sign-in.js';

/** First run: creates the administrator, available only while no user exists. */
@Component({
  selector: 'app-setup-page',
  imports: [LucideLibraryBig, LucideLoaderCircle, FormsModule, TranslatePipe, ButtonModule, PasswordField],
  providers: [SignIn],
  templateUrl: './setup-page.html',
  styleUrl: './setup-page.scss',
})
export class SetupPage {
  protected readonly form = inject(SignIn);
  protected readonly username = signal('');
  protected readonly password = signal('');
  protected readonly confirmation = signal('');
  /** A typed confirmation that differs from the password, shown while typing. */
  protected readonly mismatch = computed(() => this.confirmation() !== '' && this.confirmation() !== this.password());
  /** Creating the administrator is offered only for a valid form. */
  protected readonly valid = computed(
    () => validUsername(this.username()) && validPassword(this.password()) && this.password() === this.confirmation(),
  );

  protected submit() {
    void this.form.setup(this.username(), this.password(), this.confirmation());
  }
}
