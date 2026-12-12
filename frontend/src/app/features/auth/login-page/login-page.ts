import { LucideLibraryBig, LucideLoaderCircle } from '@lucide/angular';
import { Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { PasswordField } from '../../../shared/ui/password-field/password-field.js';
import { SignIn } from '../data-access/sign-in.js';

/** Sign-in; accounts are created only by administrators, so no registration is offered. */
@Component({
  selector: 'app-login-page',
  imports: [LucideLibraryBig, LucideLoaderCircle, FormsModule, TranslatePipe, ButtonModule, PasswordField],
  providers: [SignIn],
  templateUrl: './login-page.html',
  styleUrl: './login-page.scss',
})
export class LoginPage {
  protected readonly form = inject(SignIn);
  protected readonly username = signal('');
  protected readonly password = signal('');

  protected submit() {
    void this.form.login(this.username(), this.password());
  }
}
