import { SettingsSection } from '../../../shared/ui/settings-section/settings-section.js';
import { registerPagePart } from '../../../shared/ui/page-form.js';
import { LucideLoaderCircle, LucidePower, LucideRefreshCw, LucideTriangleAlert } from '@lucide/angular';
import { Component, DestroyRef, computed, effect, inject, signal, untracked } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { TagModule } from '@openng/optimus-ui/tag';
import { TooltipModule } from '@openng/optimus-ui/tooltip';
import { errorCodeMessage } from '../../../core/api/api-errors.js';
import {
  RUNNER_LIMITS,
  RUNNER_UPDATE_POLICIES,
  type RunnerOffer,
  type RunnerSettings as SavedRunnerSettings,
  type RunnerSettingsDraft,
} from '../../../core/api/runner.models.js';
import { UiBytes } from '../../../shared/presentation/ui-bytes.js';
import { UiDate } from '../../../shared/presentation/ui-date.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { RunnerState, warnsAboutOnlineImages } from '../data-access/runner.js';
import { refusedSolver, solverDrafts, solversToSave, type ChallengeSolverDraft } from '../data-access/challenge-solvers.js';
import { ChallengeSolverList } from '../challenge-solver-list/challenge-solver-list.js';
import { ChallengeSolverSettings } from '../challenge-solver-settings/challenge-solver-settings.js';

type NumericField =
  | 'idleMinutes'
  | 'recycleMegabytes'
  | 'workers'
  | 'solverIdleMinutes'
  | 'imageOverflowQuotaMegabytes'
  | 'stalledClientSeconds'
  | 'onlineImagesPerReading';

/**
 * The Runner page of the server settings (administrators): the runner process (state, version,
 * memory, generation) with its restart, which asks for confirmation with the number of operations
 * it interrupts; every runner setting; and runner updates (the available version with its install
 * action, releases that cannot be used with their reason, the update policy, a manual check and the
 * returns to the previous or the bundled runner). The launch command never appears here.
 */
@Component({
  selector: 'app-runner-settings',
  imports: [
    SettingsSection,
    LucideLoaderCircle,
    LucidePower,
    LucideRefreshCw,
    LucideTriangleAlert,
    FormsModule,
    ChallengeSolverList,
    ChallengeSolverSettings,
    TranslatePipe,
    ButtonModule,
    TagModule,
    TooltipModule,
    UiBytes,
    UiDate,
  ],
  providers: [RunnerState],
  templateUrl: './runner-settings.html',
  styleUrl: './runner-settings.scss',
})
export class RunnerSettings {
  protected readonly state = inject(RunnerState);
  private readonly confirmation = inject(Confirmation);
  private readonly destroyRef = inject(DestroyRef);

  protected readonly limits = RUNNER_LIMITS;
  protected readonly policies = RUNNER_UPDATE_POLICIES;
  protected readonly draft = signal<RunnerSettingsDraft | null>(null);
  /** The challenge solvers in the order shown, apart from the rest of the draft for their row keys. */
  protected readonly solvers = signal<ChallengeSolverDraft[]>([]);
  protected readonly refused = signal<{ index: number; error: string } | null>(null);
  protected readonly recycle = signal(false);
  protected readonly formError = signal('');
  protected readonly process = computed(() => this.state.status()?.process ?? null);
  protected readonly releases = computed(() => this.state.status()?.releases ?? null);
  /** Above what HTTP/1.1 browsers use, the tab explains the value's limits; saving is still allowed. */
  protected readonly onlineImagesWarning = computed(() => warnsAboutOnlineImages(this.draft()?.onlineImagesPerReading));
  protected readonly ineligible = computed(() => this.releases()?.offers.filter((offer) => !offer.eligible) ?? []);
  protected readonly busy = this.state.busy;
  protected readonly errorCode = errorCodeMessage;

  constructor() {
    effect(() => {
      const saved = this.state.settings();

      if (saved) {
        untracked(() => this.reset(saved));
      }
    });
    registerPagePart(
      () => this.draft() !== null && !this.busy(),
      () => this.settingsDraft(),
      ({ runner }: { runner: SavedRunnerSettings }) => this.state.applySettings(runner),
    );
    void this.state.load();
  }

  protected number(key: NumericField, value: number) {
    this.draft.update((current) => (current ? { ...current, [key]: value } : current));
  }

  protected overflow(value: boolean) {
    this.draft.update((current) => (current ? { ...current, imageOverflowEnabled: value } : current));
  }

  protected policy(value: RunnerSettingsDraft['updatePolicy']) {
    this.draft.update((current) => (current ? { ...current, updatePolicy: value } : current));
  }

  protected toggleRecycle(value: boolean) {
    this.recycle.set(value);

    if (value) {
      this.draft.update((current) => (current && current.recycleMegabytes === null ? { ...current, recycleMegabytes: 1024 } : current));
    }
  }

  private settingsDraft() {
    const draft = this.draft();
    const saved = this.state.settings();

    if (!draft || !saved) return null;

    const value: RunnerSettingsDraft = {
      ...draft,
      recycleMegabytes: this.recycle() ? draft.recycleMegabytes : null,
      solvers: solversToSave(this.solvers()),
    };
    const invalid = this.invalid(value, saved);
    const refused = refusedSolver(value.solvers);

    this.formError.set(invalid);
    this.refused.set(refused);

    return invalid || refused ? null : { runner: value };
  }

  /** Restarts after a destructive confirmation that tells how many operations it interrupts. */
  protected async restart() {
    const operations = await this.state.restartImpact();

    if (operations === null) {
      return;
    }

    const accepted = await this.confirmation.ask(
      {
        header: 'runner.restart.title',
        message: operations > 0 ? 'runner.restart.messageBusy' : 'runner.restart.messageIdle',
        params: { count: operations },
        accept: 'runner.restart.accept',
        reject: 'runner.cancel',
        destructive: true,
      },
      this.destroyRef,
    );

    if (accepted) {
      void this.state.restart();
    }
  }

  protected reason(offer: RunnerOffer) {
    return `runner.reasons.${offer.reason ?? 'UNKNOWN'}`;
  }

  private reset(saved: SavedRunnerSettings) {
    this.draft.set({
      idleMinutes: saved.idleMinutes,
      recycleMegabytes: saved.recycleMegabytes,
      workers: saved.workers,
      solverIdleMinutes: saved.solverIdleMinutes,
      solvers: saved.solvers,
      imageOverflowEnabled: saved.imageOverflowEnabled,
      imageOverflowQuotaMegabytes: saved.imageOverflowQuotaMegabytes,
      stalledClientSeconds: saved.stalledClientSeconds,
      updatePolicy: saved.updatePolicy,
      onlineImagesPerReading: saved.onlineImagesPerReading,
    });
    this.solvers.set(solverDrafts(saved.solvers));
    this.refused.set(null);
    this.recycle.set(saved.recycleMegabytes !== null);
    this.formError.set('');
  }

  private invalid(value: RunnerSettingsDraft, saved: SavedRunnerSettings): string {
    const within = (number: number | null, range: { min: number; max: number }) =>
      number !== null && Number.isInteger(number) && number >= range.min && number <= range.max;

    if (!within(value.idleMinutes, RUNNER_LIMITS.idleMinutes)) {
      return 'runner.errors.INVALID_RUNNER_IDLE';
    }

    if (value.recycleMegabytes !== null && !within(value.recycleMegabytes, RUNNER_LIMITS.recycleMegabytes)) {
      return 'runner.errors.INVALID_RUNNER_RECYCLE';
    }

    if (!Number.isInteger(value.workers) || value.workers < 1) {
      return 'runner.errors.INVALID_RUNNER_WORKERS';
    }

    if (value.workers > saved.maxWorkers && value.workers !== saved.workers) {
      return 'runner.errors.RUNNER_WORKERS_ABOVE_MAX';
    }

    if (!within(value.solverIdleMinutes, RUNNER_LIMITS.solverIdleMinutes)) {
      return 'runner.errors.INVALID_SOLVER_IDLE';
    }

    if (!within(value.imageOverflowQuotaMegabytes, RUNNER_LIMITS.imageOverflowQuotaMegabytes)) {
      return 'runner.errors.INVALID_OVERFLOW_QUOTA';
    }

    if (!within(value.stalledClientSeconds, RUNNER_LIMITS.stalledClientSeconds)) {
      return 'runner.errors.INVALID_STALLED_CLIENT';
    }

    if (!within(value.onlineImagesPerReading, RUNNER_LIMITS.onlineImagesPerReading)) {
      return 'runner.errors.INVALID_ONLINE_IMAGES_PER_READING';
    }

    return '';
  }
}
