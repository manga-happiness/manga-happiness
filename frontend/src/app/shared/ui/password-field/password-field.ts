import { LucideEye, LucideEyeOff } from '@lucide/angular';
import { Component, afterNextRender, input, model, viewChild } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { Password, PasswordModule } from '@openng/optimus-ui/password';

/**
 * The application's password input: the Optimus UI password component, masked initially, with a
 * show/hide button reachable by mouse and keyboard and a translated accessible name. With
 * `feedback` it shows the component's strength meter with translated labels; the meter is only
 * informative and never blocks submission (only the minimum length does). With `initiallyVisible`
 * the value starts shown (webhook header values), still with the button to hide it.
 */
@Component({
  selector: 'app-password-field',
  imports: [LucideEye, LucideEyeOff, FormsModule, TranslatePipe, PasswordModule],
  templateUrl: './password-field.html',
  styleUrl: './password-field.scss',
})
export class PasswordField {
  readonly inputId = input.required<string>();
  /** Translation key of the visible label, which is also the accessible name. */
  readonly label = input.required<string>();
  readonly feedback = input(false);
  readonly autocomplete = input<'current-password' | 'new-password' | 'off'>('current-password');
  readonly disabled = input(false);
  /** Starts with the value shown instead of masked. */
  readonly initiallyVisible = input(false);
  /** Translation key of a validation error shown under the field. */
  readonly error = input('');
  readonly reserveErrorSpace = input(true);
  readonly value = model('');
  private readonly field = viewChild(Password);

  constructor() {
    afterNextRender(() => {
      const field = this.field();

      if (this.initiallyVisible() && field) {
        field.unmasked = true;
      }
    });
  }
}
