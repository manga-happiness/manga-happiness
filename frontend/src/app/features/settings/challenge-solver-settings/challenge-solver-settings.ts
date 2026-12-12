import { registerPagePart } from '../../../shared/ui/page-form.js';
import { Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { RuntimeApi } from '../../../core/api/runtime-api.js';
import { CHALLENGE_SOLVER_MAX } from '../../../core/api/runtime.models.js';
import { errorMessage } from '../../../core/api/api-errors.js';

@Component({
  selector: 'app-challenge-solver-settings',
  imports: [FormsModule, TranslatePipe],
  templateUrl: './challenge-solver-settings.html',
  styleUrl: './challenge-solver-settings.scss',
})
export class ChallengeSolverSettings {
  private readonly api = inject(RuntimeApi);
  protected readonly max = CHALLENGE_SOLVER_MAX;
  protected readonly limit = signal(1);
  protected readonly loaded = signal(false);
  protected readonly loadError = signal('');
  protected readonly error = signal('');

  constructor() {
    registerPagePart(
      this.loaded,
      () => this.draft(),
      ({ solver }: { solver: { maxConcurrent: number } }) => this.limit.set(solver.maxConcurrent),
    );
    void this.load();
  }

  protected async load() {
    this.loadError.set('');

    try {
      this.limit.set((await this.api.challengeSolver()).maxConcurrent);
      this.loaded.set(true);
    } catch (error) {
      this.loadError.set(errorMessage(error));
    }
  }

  private draft() {
    const maxConcurrent = this.limit();
    const valid = Number.isInteger(maxConcurrent) && maxConcurrent >= 1 && maxConcurrent <= this.max;

    this.error.set(valid ? '' : 'settings.solver.invalid');

    return valid ? { solver: { maxConcurrent } } : null;
  }
}
