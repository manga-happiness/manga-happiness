import { LucideArrowRight, LucideCircleCheck, LucideLoaderCircle, LucideRefreshCw, LucideShieldAlert } from '@lucide/angular';
import { DOCUMENT } from '@angular/common';
import { Component, computed, DestroyRef, inject, signal } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { map } from 'rxjs';
import { RuntimeApi } from '../../../core/api/runtime-api.js';
import { errorMessage } from '../../../core/api/api-errors.js';
import { applicationUrl } from '../../../core/api/application-url.js';
import type { Intervention } from '../../../core/api/runtime.models.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { SourceAvailability } from '../../../core/source-availability/source-availability.js';
import { interventionEndLabel, interventionEndText } from '../../../shared/presentation/intervention-end.js';
import { statusLabel } from '../../../shared/presentation/status-label.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';

const ENDED = new Set(['RESOLVED', 'EXPIRED', 'CANCELLED', 'BROWSER_LOST']);

/** Pending interventions; `/interventions/:id` follows the current route parameter. */
@Component({
  selector: 'app-interventions-page',
  imports: [
    LucideArrowRight,
    LucideCircleCheck,
    LucideLoaderCircle,
    LucideRefreshCw,
    LucideShieldAlert,
    TranslatePipe,
    RouterLink,
    ButtonModule,
  ],
  templateUrl: './interventions-page.html',
  styleUrl: './interventions-page.scss',
})
export class InterventionsPage {
  private readonly api = inject(RuntimeApi);
  private readonly confirmation = inject(Confirmation);
  private readonly owner = inject(DestroyRef);
  private readonly document = inject(DOCUMENT);
  private readonly view = this.document.defaultView;
  protected readonly runtime = inject(RuntimeStatus);
  protected readonly availability = inject(SourceAvailability);
  protected readonly label = statusLabel;
  protected readonly endLabel = interventionEndLabel;
  protected readonly endText = interventionEndText;
  protected readonly ended = (item: Intervention) => ENDED.has(item.state);
  protected readonly selectedId = toSignal(inject(ActivatedRoute).paramMap.pipe(map((params) => params.get('id'))), { initialValue: null });
  protected readonly error = signal('');
  protected readonly busy = signal('');
  private readonly updatingState = signal(false);
  protected readonly updating = this.updatingState.asReadonly();
  protected readonly items = computed(() => {
    const selected = this.selectedId();

    return this.runtime.snapshot().interventions.filter((i) => !selected || i.id === selected);
  });
  protected readonly canClear = computed(() => this.runtime.snapshot().interventions.some(this.ended));

  constructor() {
    void this.refresh();
  }

  protected async refresh() {
    try {
      await this.runtime.refreshRuntime();
      this.error.set('');
    } catch (error) {
      this.error.set(errorMessage(error));
    }
  }

  protected async cancel(item: Intervention) {
    const accepted = await this.confirmation.ask(
      {
        header: 'interventions.cancel',
        message: 'interventions.cancelConfirm',
        accept: 'interventions.cancel',
        reject: 'interventions.keep',
        destructive: true,
      },
      this.owner,
    );

    if (accepted) await this.update(() => this.api.cancelIntervention(item.id));
  }

  protected async clearHistory() {
    const accepted = await this.confirmation.ask(
      {
        header: 'interventions.clear',
        message: 'interventions.clearConfirm',
        accept: 'interventions.clear',
        reject: 'interventions.keep',
        destructive: true,
      },
      this.owner,
    );

    if (accepted) await this.update(() => this.api.clearInterventionHistory());
  }

  private async update(action: () => Promise<unknown>) {
    if (this.updating()) return;
    this.updatingState.set(true);
    this.error.set('');

    try {
      await action();
      await this.refresh();
    } catch (error) {
      this.error.set(errorMessage(error));
    } finally {
      this.updatingState.set(false);
    }
  }

  /** Opens the authorized desktop in a new window with a fresh, short-lived access URL. */
  protected async open(item: Intervention) {
    const popup = this.view?.open('', '_blank');

    if (!popup) {
      this.error.set('interventions.popup');

      return;
    }

    popup.opener = null;
    this.busy.set(item.id);
    this.error.set('');

    try {
      const access = await this.api.access(item.id);

      if (!access.url.startsWith('/') || access.url.startsWith('//') || access.expiresAt <= Date.now()) {
        throw new Error('Unavailable access');
      }

      popup.location.href = applicationUrl(access.url, this.document.baseURI);
    } catch (error) {
      popup.close();
      this.error.set(errorMessage(error));
      await this.refresh();
    } finally {
      this.busy.set('');
    }
  }
}
