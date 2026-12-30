import { CdkDrag, CdkDragHandle, CdkDropList, moveItemInArray, type CdkDragDrop } from '@angular/cdk/drag-drop';
import { Component, computed, input, model } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { LucideGripVertical } from '@lucide/angular';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import {
  CHALLENGE_SOLVERS_MAX,
  RUNNER_LIMITS,
  SOLVER_SCOPES,
  SOLVER_SERVICES,
  type SolverScope,
  type SolverService,
} from '../../../core/api/runner.models.js';
import { withScope, withService, type ChallengeSolverDraft } from '../data-access/challenge-solvers.js';

/**
 * The challenge solvers in the order they are tried, reordered by dragging or with the up and down buttons. It only
 * edits the draft of the page, whose single save button writes it.
 */
@Component({
  selector: 'app-challenge-solver-list',
  imports: [CdkDrag, CdkDragHandle, CdkDropList, FormsModule, LucideGripVertical, TranslatePipe, ButtonModule],
  templateUrl: './challenge-solver-list.html',
  styleUrl: './challenge-solver-list.scss',
})
export class ChallengeSolverList {
  readonly solvers = model.required<ChallengeSolverDraft[]>();
  /** The entry the last save refused and why. */
  readonly refused = input<{ index: number; error: string } | null>(null);
  /** False when the active runner is too old to try more than the first one. */
  readonly severalSolvers = input<boolean | null>(null);
  /** False when the active runner is too old to pass the checks of a site in a solver. */
  readonly siteChecks = input<boolean | null>(null);
  protected readonly limits = RUNNER_LIMITS.solverTimeoutSeconds;
  protected readonly services = SOLVER_SERVICES;
  protected readonly scopes = SOLVER_SCOPES;
  protected readonly full = computed(() => this.solvers().length >= CHALLENGE_SOLVERS_MAX);
  protected readonly unused = computed(() => !this.solvers().some(({ enabled }) => enabled));
  protected readonly olderRunner = computed(
    () => this.severalSolvers() === false && this.solvers().filter(({ enabled }) => enabled).length > 1,
  );
  protected readonly checksUnavailable = computed(
    () => this.siteChecks() === false && this.solvers().some(({ enabled, scopes }) => enabled && scopes.includes('SITE_CHECKS')),
  );
  private added = 0;

  protected add() {
    if (this.full()) return;

    this.solvers.update((solvers) => [
      ...solvers,
      {
        key: `new-${++this.added}`,
        id: null,
        name: '',
        url: '',
        enabled: true,
        // A check of the site itself opens several pages, so a trawl gets longer than a challenge needs.
        timeoutSeconds: 120,
        service: 'TRAWL',
        scopes: [...SOLVER_SCOPES.TRAWL],
      },
    ]);
  }

  protected update(key: string, patch: Partial<ChallengeSolverDraft>) {
    this.solvers.update((solvers) => solvers.map((solver) => (solver.key === key ? { ...solver, ...patch } : solver)));
  }

  protected changeService(solver: ChallengeSolverDraft, service: SolverService) {
    this.update(solver.key, withService(solver, service));
  }

  protected use(solver: ChallengeSolverDraft, scope: SolverScope, used: boolean) {
    this.update(solver.key, { scopes: withScope(solver, scope, used) });
  }

  protected drop(event: CdkDragDrop<ChallengeSolverDraft[]>) {
    this.move(event.previousIndex, event.currentIndex);
  }

  protected move(from: number, to: number) {
    if (to < 0 || to >= this.solvers().length || from === to) return;

    const solvers = [...this.solvers()];

    moveItemInArray(solvers, from, to);
    this.solvers.set(solvers);
  }

  protected remove(key: string) {
    this.solvers.update((solvers) => solvers.filter((solver) => solver.key !== key));
  }
}
