import { LucideArrowRight, LucideCircleCheck, LucideLoaderCircle, LucideRefreshCw, LucideShieldAlert } from '@lucide/angular';
import { DOCUMENT } from '@angular/common';
import { Component, computed, inject, signal } from '@angular/core';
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
  protected readonly items = computed(() => {
    const selected = this.selectedId();

    return this.runtime.snapshot().interventions.filter((i) => !selected || i.id === selected);
  });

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
