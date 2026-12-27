import { LucideLoaderCircle, LucideMonitorSmartphone } from '@lucide/angular';
import { Component, inject } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { UiDate } from '../../../shared/presentation/ui-date.js';
import { ActiveSessions } from '../data-access/active-sessions.js';
import { deviceSummary } from '../data-access/device-summary.js';

/**
 * The **Sessões ativas** section of the account screen: every session of the signed-in user with its
 * device (summarized from the User-Agent, which is also shown as received), address, start and last
 * use, and which one is this session. **Encerrar** ends one and **Encerrar todas as outras** every
 * other, each after a confirmation.
 */
@Component({
  selector: 'app-active-sessions-section',
  imports: [LucideLoaderCircle, LucideMonitorSmartphone, TranslatePipe, ButtonModule, UiDate],
  templateUrl: './active-sessions-section.html',
  styleUrl: './active-sessions-section.scss',
})
export class ActiveSessionsSection {
  protected readonly sessions = inject(ActiveSessions);
  protected readonly device = deviceSummary;

  constructor() {
    void this.sessions.load();
  }
}
