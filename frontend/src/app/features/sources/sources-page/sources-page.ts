import { Component, computed, effect, inject } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { ActivatedRoute, Router, RouterLink, RouterLinkActive } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { map } from 'rxjs';
import { AutomationApi } from '../../../core/api/automation-api.js';
import type { RepositoryRefreshes } from '../../../core/api/automation.models.js';
import { AuthSession } from '../../../core/auth/auth-session.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { SourceAvailability } from '../../../core/source-availability/source-availability.js';
import { UiNumber } from '../../../shared/presentation/ui-number.js';
import { SearchPage } from '../../catalog/search-page/search-page.js';
import { RepositoryManagement } from '../repository-management/repository-management.js';
import { SourceInstallations } from '../source-installations/source-installations.js';

/** A repository refresh started less than this long ago is not repeated when the page opens. */
export const REPOSITORY_REFRESH_MIN_INTERVAL_MS = 60_000;

/**
 * Whether opening the sources page should refresh every repository index, as "Atualizar agora"
 * does: never while a refresh runs nor within a minute of the latest one starting.
 */
export function repositoryRefreshDue(state: RepositoryRefreshes, now: number): boolean {
  if (state.running) {
    return false;
  }

  return !state.latest || now - state.latest.startedAt >= REPOSITORY_REFRESH_MIN_INTERVAL_MS;
}

/** Hosts discovery and management tabs. */
@Component({
  selector: 'app-sources-page',
  imports: [TranslatePipe, UiNumber, RouterLink, RouterLinkActive, RepositoryManagement, SourceInstallations, SearchPage],
  templateUrl: './sources-page.html',
  styleUrl: './sources-page.scss',
})
export class SourcesPage {
  private readonly router = inject(Router);
  private readonly runtime = inject(RuntimeStatus);
  private readonly auth = inject(AuthSession);
  private readonly automation = inject(AutomationApi);
  protected readonly availability = inject(SourceAvailability);
  protected readonly admin = computed(() => this.auth.hasRole('admin'));
  protected readonly searchEnabled = computed(() => this.availability.installations().length > 0);
  protected readonly sourcesTabEnabled = computed(() => this.searchEnabled() || this.availability.hasRepositories());
  protected readonly noInstallations = computed(
    () => this.availability.managementReady() && !this.availability.managementError() && !this.searchEnabled(),
  );
  private readonly section = toSignal(inject(ActivatedRoute).data.pipe(map((data) => data['section'])), { requireSync: true });
  protected readonly repositoriesTab = computed(() => this.section() === 'repositories');
  protected readonly searchTab = computed(() => this.section() === 'search');

  constructor() {
    effect(() => {
      if (!this.searchTab() || !this.noInstallations()) {
        return;
      }

      if (this.sourcesTabEnabled()) {
        void this.router.navigateByUrl('/sources/installed', { replaceUrl: true });
      } else if (this.admin() && this.availability.repositoriesReady() && !this.sourcesTabEnabled()) {
        void this.router.navigateByUrl('/sources/repositories', { replaceUrl: true });
      }
    });

    if (this.admin()) {
      void this.refreshRepositoriesIfDue();
    }

    if (this.repositoriesTab()) {
      void this.availability.reloadSourceManagement();
    } else {
      void this.reload();
    }
  }

  /** Starts the repository refresh unless one runs or started within the last minute. */
  private async refreshRepositoriesIfDue() {
    try {
      if (repositoryRefreshDue(await this.automation.repositoryRefreshes(), Date.now())) {
        await this.automation.runRepositoryRefresh();
      }
    } catch {
      /* A run started meanwhile or an unreachable server leaves the known catalog in place. */
    }
  }

  protected async reload() {
    await this.availability.retrySources();

    try {
      await this.runtime.refreshRuntime();
    } catch {
      /* Source cards remain usable while the runtime reconnects. */
    }
  }
}
