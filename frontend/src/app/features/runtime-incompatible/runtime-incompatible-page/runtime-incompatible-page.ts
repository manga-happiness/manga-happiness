import { LucideLoaderCircle } from '@lucide/angular';
import { Component, computed, inject } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { errorCodeMessage } from '../../../core/api/api-errors.js';
import { COMPATIBILITY_INTERVAL_MS, RunnerCompatibility } from '../../../core/runtime-status/runner-compatibility.js';

/**
 * Blocking page shown on every route while the source runner is another version. It explains the
 * failure, how to fix it and returns to the previous screen once a compatible runner answers.
 */
@Component({
  selector: 'app-runtime-incompatible-page',
  imports: [LucideLoaderCircle, TranslatePipe, ButtonModule],
  templateUrl: './runtime-incompatible-page.html',
  styleUrl: './runtime-incompatible-page.scss',
})
export class RuntimeIncompatiblePage {
  protected readonly compatibility = inject(RunnerCompatibility);
  protected readonly reason = computed(() => {
    const code = this.compatibility.code();

    return code ? errorCodeMessage(code) : null;
  });
  protected readonly seconds = COMPATIBILITY_INTERVAL_MS / 1000;
}
