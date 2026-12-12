import { LucideChevronDown, LucideLoaderCircle } from '@lucide/angular';
import { Component, DestroyRef, effect, inject, input, signal, untracked, viewChild } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { Popover } from '@openng/optimus-ui/popover';
import { AutomationApi } from '../../../core/api/automation-api.js';
import type { CheckMode, WorkSchedule } from '../../../core/api/automation.models.js';
import { errorMessage } from '../../../core/api/api-errors.js';
import { UiDate } from '../../../shared/presentation/ui-date.js';

/**
 * The scheduled chapter check of one library work: the interval in use and the next check, and a
 * check of this work now for curators and administrators. Only administrators choose a fixed
 * interval or no scheduled checks ([editable]), as automation is server configuration.
 */
@Component({
  selector: 'app-work-check-schedule',
  imports: [LucideChevronDown, LucideLoaderCircle, FormsModule, TranslatePipe, ButtonModule, Popover, UiDate],
  templateUrl: './work-check-schedule.html',
  styleUrl: './work-check-schedule.scss',
})
export class WorkCheckSchedule {
  readonly libraryId = input.required<string>();
  /** Administrators change the mode; curators only see it and check now. */
  readonly editable = input(false);
  private readonly api = inject(AutomationApi);
  protected readonly schedule = signal<WorkSchedule | null>(null);
  protected readonly mode = signal<CheckMode>('AUTO');
  protected readonly fixedDays = signal(7);
  /** `save` or `run` while that action is sent. */
  protected readonly busy = signal<string | null>(null);
  protected readonly error = signal('');
  protected readonly status = signal('');
  private readonly panel = viewChild.required(Popover);
  private operation = 0;

  constructor() {
    inject(DestroyRef).onDestroy(() => this.operation++);
    effect(() => {
      const id = this.libraryId();

      untracked(() => {
        if (this.operation) {
          this.panel().hide();
        }

        void this.load(id);
      });
    });
  }

  private async load(id: string) {
    const operation = ++this.operation;

    this.schedule.set(null);
    this.busy.set(null);
    this.error.set('');
    this.status.set('');

    try {
      const value = await this.api.workSchedule(id);

      if (operation === this.operation) {
        this.apply(value);
      }
    } catch (error) {
      if (operation === this.operation) {
        this.error.set(errorMessage(error));
      }
    }
  }

  protected save() {
    const days = this.mode() === 'FIXED' ? Math.trunc(Number(this.fixedDays())) : null;

    void this.act('save', 'checks.workSaved', () => this.api.saveWorkSchedule(this.libraryId(), this.mode(), days));
  }

  protected run() {
    void this.act('run', 'checks.workStarted', async () => {
      await this.api.runCheck(this.libraryId());
    });
  }

  private apply(value: WorkSchedule) {
    this.schedule.set(value);
    this.mode.set(value.mode);
    this.fixedDays.set(value.fixedDays ?? value.intervalDays ?? 7);
  }

  private async act(kind: string, success: string, action: () => Promise<WorkSchedule | void>) {
    const operation = ++this.operation;

    this.busy.set(kind);
    this.error.set('');
    this.status.set('');

    try {
      const value = await action();

      if (operation === this.operation) {
        if (value) {
          this.apply(value);
        }

        this.status.set(success);
      }
    } catch (error) {
      if (operation === this.operation) {
        this.error.set(errorMessage(error));
      }
    } finally {
      if (operation === this.operation) {
        this.busy.set(null);
      }
    }
  }
}
