import { LucideArrowRight, LucideLoaderCircle, LucideRotateCcw, LucideTrash2 } from '@lucide/angular';
import { Component, DestroyRef, ElementRef, Injector, afterNextRender, computed, effect, inject, signal, viewChild } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { Chip } from '@openng/optimus-ui/chip';
import { DownloadsApi } from '../../../core/api/downloads-api.js';
import { SourceManagementApi } from '../../../core/api/source-management-api.js';
import { errorCodeMessage, errorMessage } from '../../../core/api/api-errors.js';
import type { Source } from '../../../core/api/catalog.models.js';
import type { SourceInstallation, SourceOffer, SourceOperation } from '../../../core/api/source-management.models.js';
import { operationTerminal } from '../../../core/api/source-management.models.js';
import { AuthSession } from '../../../core/auth/auth-session.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { SourceAvailability } from '../../../core/source-availability/source-availability.js';
import { statusLabel } from '../../../shared/presentation/status-label.js';
import { UiNumber } from '../../../shared/presentation/ui-number.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { SourceSettings } from '../source-settings/source-settings.js';

const offersPerPage = 6;
const capabilityLabels: Record<string, string> = {
  popular: 'sourceManager.capabilityPopular',
  latestUpdates: 'sourceManager.capabilityLatest',
  filters: 'sourceManager.capabilityFilters',
  dynamicFilters: 'sourceManager.capabilityDynamicFilters',
  preferences: 'sourceManager.capabilityPreferences',
  browserVerification: 'sourceManager.capabilityBrowser',
  imageUrlResolution: 'sourceManager.capabilityImageResolution',
};

/**
 * Installed sources, the paginated catalog dialog for explicit installation and coordinated
 * lifecycle operations (updates waiting for downloads, cancellation and partial cleanup).
 */
@Component({
  selector: 'app-source-installations',
  imports: [
    LucideArrowRight,
    LucideLoaderCircle,
    LucideRotateCcw,
    LucideTrash2,
    SourceSettings,
    FormsModule,
    RouterLink,
    TranslatePipe,
    Chip,
    UiNumber,
  ],
  templateUrl: './source-installations.html',
  styleUrl: './source-installations.scss',
})
export class SourceInstallations {
  private readonly api = inject(SourceManagementApi);
  private readonly downloadsApi = inject(DownloadsApi);
  private readonly runtime = inject(RuntimeStatus);
  private readonly injector = inject(Injector);
  protected readonly availability = inject(SourceAvailability);
  /** Installing, updating, uninstalling and cancelling operations are administration. */
  protected readonly admin = computed(() => this.auth.hasRole('admin'));
  private readonly auth = inject(AuthSession);
  protected readonly offers = this.availability.offers;
  protected readonly runnableSources = computed(() => new Map(this.availability.sources().map((source) => [source.id, source])));
  protected readonly selected = signal<Source | null>(null);
  protected readonly offerName = signal('');
  protected readonly includeNsfw = signal(false);
  protected readonly hideInstalled = signal(true);
  protected readonly selectedLanguages = signal<string[]>([]);
  private readonly offerPage = signal(1);
  private readonly offerResults = viewChild.required<ElementRef<HTMLDivElement>>('offerResults');
  protected readonly error = signal('');
  protected readonly busy = signal(false);
  /** True while opening the catalog reads every repository index again. */
  protected readonly catalogRefreshing = signal(false);
  protected readonly catalogRefreshError = signal('');
  /** Repositories whose index could not be read on opening; their last valid catalog is shown. */
  protected readonly catalogStaleRepositories = signal(0);
  private catalogRefresh = 0;
  private readonly confirmation = inject(Confirmation);
  private readonly destroyRef = inject(DestroyRef);
  protected readonly activeOperations = computed(() =>
    this.availability.operations().filter((operation) => !operationTerminal(operation.phase)),
  );
  protected readonly hasDownloadBlockers = computed(() => this.activeOperations().some((operation) => operation.blockers.length > 0));
  protected readonly operationResults = signal<SourceOperation[]>([]);
  private readonly batchResultsState = signal<readonly { source: string; operation: string | null; error: string | null }[]>([]);
  /** What "update all" asked for: failures, and the requests whose operation is not listed yet with its own progress and result. */
  protected readonly batchResults = computed(() => {
    const listed = new Set(this.availability.operations().map((operation) => operation.id));

    return this.batchResultsState().filter((result) => !result.operation || !listed.has(result.operation));
  });
  protected readonly updateCandidates = computed(() =>
    this.availability.installations().flatMap((installation) => {
      if (this.availability.sourceBlocked(installation.sourceId)) return [];

      const offer = installation.updates.find((offer) => offer.compatible && offer.newerThanInstalled);

      return offer ? [{ installation, offer }] : [];
    }),
  );
  private seenTerminalIds: Set<string> | undefined;
  protected readonly status = statusLabel;
  protected readonly offerLanguages = computed(() => [...new Set(this.offers().map((offer) => offer.language.toLowerCase()))].sort());
  private readonly filteredOffers = computed(() => {
    const name = this.offerName().trim().toLowerCase();
    const languages = this.selectedLanguages();
    const installedIds = this.hideInstalled()
      ? new Set(this.availability.installations().map((installation) => installation.sourceId))
      : null;

    return this.offers().filter(
      (offer) =>
        offer.name.toLowerCase().includes(name) &&
        (this.includeNsfw() || !offer.nsfw) &&
        !installedIds?.has(offer.sourceId) &&
        (!languages.length || languages.includes(offer.language.toLowerCase())),
    );
  });
  protected readonly offerPageCount = computed(() => Math.ceil(this.filteredOffers().length / offersPerPage));
  protected readonly currentOfferPage = computed(() => Math.min(this.offerPage(), Math.max(1, this.offerPageCount())));
  protected readonly pageOffers = computed(() => {
    const start = (this.currentOfferPage() - 1) * offersPerPage;

    return this.filteredOffers().slice(start, start + offersPerPage);
  });

  constructor() {
    this.destroyRef.onDestroy(() => this.catalogRefresh++);
    effect(() => {
      const selected = this.selected();

      if (selected && !this.runnableSources().has(selected.id)) {
        this.selected.set(null);
      }
    });
    effect(() => {
      if (!this.availability.managementReady()) {
        return;
      }

      const completed = this.availability.operations().filter((operation) => operationTerminal(operation.phase));
      const previousIds = this.seenTerminalIds;

      this.seenTerminalIds = new Set(completed.map((operation) => operation.id));

      // The first loaded snapshot establishes which results already belong to history.
      if (!previousIds) {
        return;
      }

      const newResults = completed.filter((operation) => !previousIds.has(operation.id));

      if (newResults.length) {
        this.operationResults.update((results) => [...newResults, ...results]);
      }
    });
    void this.availability.reloadSourceManagement().catch((error: unknown) => {
      this.error.set(errorMessage(error));
    });
  }

  protected dismissOperationResult(id: string) {
    this.operationResults.update((results) => results.filter((result) => result.id !== id));
  }

  protected code(code: string | null) {
    return errorCodeMessage(code);
  }

  protected enabledCapabilities(offer: SourceOffer) {
    return Object.entries(offer.capabilities ?? {})
      .filter(([, enabled]) => enabled === true)
      .map(([key]) => capabilityLabels[key] ?? key);
  }

  protected repositoryName(id: string | null) {
    return id ? this.availability.repositoryName(id) : undefined;
  }

  protected select(source: Source) {
    this.selected.set({ ...source });
  }

  protected sourceName(id: string) {
    return this.availability.installationName(id);
  }

  protected installed(id: string) {
    return this.availability.installations().some((s) => s.sourceId === id);
  }

  protected changeOfferPage(page: number) {
    this.offerPage.set(page);
    this.offerResults().nativeElement.scrollTop = 0;
  }

  protected toggleOfferLanguage(language: string) {
    this.selectedLanguages.update((languages) =>
      languages.includes(language) ? languages.filter((value) => value !== language) : [...languages, language],
    );
    this.changeOfferPage(1);
  }

  /** Opens the catalog dialog with default filters after the current render. */
  protected openInstallDialog(dialog: HTMLDialogElement) {
    this.offerName.set('');
    this.includeNsfw.set(false);
    this.hideInstalled.set(true);
    this.selectedLanguages.set([]);
    this.changeOfferPage(1);
    this.error.set('');
    void this.refreshCatalog();
    afterNextRender(
      () => {
        if (dialog.isConnected && !dialog.open) {
          dialog.showModal();
        }
      },
      { injector: this.injector },
    );
  }

  /**
   * Reads every repository index again so the dialog lists the latest offers. The offers already
   * known stay visible meanwhile; a failure keeps them and is reported in the dialog.
   */
  private async refreshCatalog() {
    const refresh = ++this.catalogRefresh;

    this.catalogRefreshing.set(true);
    this.catalogRefreshError.set('');
    this.catalogStaleRepositories.set(0);

    try {
      const repositories = await this.api.refreshRepositories();

      if (refresh !== this.catalogRefresh) {
        return;
      }

      this.catalogStaleRepositories.set(repositories.filter((repository) => repository.errorCode !== null).length);
      await this.availability.reloadSourceManagement();
    } catch (error) {
      if (refresh === this.catalogRefresh) {
        this.catalogRefreshError.set(errorMessage(error));
      }
    } finally {
      if (refresh === this.catalogRefresh) {
        this.catalogRefreshing.set(false);
      }
    }
  }

  private async command(action: () => Promise<unknown>) {
    if (this.busy()) {
      return;
    }

    this.busy.set(true);
    this.error.set('');

    try {
      await action();
      await Promise.all([this.availability.reloadSourceManagement(), this.runtime.refresh()]);
    } catch (error) {
      this.error.set(errorMessage(error));
    } finally {
      this.busy.set(false);
    }
  }

  protected install(offer: SourceOffer) {
    return this.command(() => this.api.install(offer));
  }

  protected update(installed: SourceInstallation, offer: SourceOffer) {
    return this.command(() => this.api.update(installed, offer));
  }

  protected updateAll() {
    const candidates = this.updateCandidates();

    if (!this.admin() || !candidates.length) return;

    return this.command(async () => {
      this.batchResultsState.set([]);
      const remaining = candidates.values();
      const submit = async () => {
        for (const { installation, offer } of remaining) {
          let operation: string | null = null;
          let failure: string | null = null;

          try {
            operation = (await this.api.update(installation, offer)).id;
          } catch (error) {
            failure = errorMessage(error);
          }

          if (this.destroyRef.destroyed) return;

          this.batchResultsState.update((results) => [...results, { source: installation.name, operation, error: failure }]);
        }
      };

      await Promise.all(Array.from({ length: Math.min(candidates.length, 3) }, submit));
    });
  }

  protected cancel(operation: SourceOperation) {
    return this.command(() => this.api.cancelOperation(operation));
  }

  protected jobAction(id: string, action: 'resume' | 'cancel') {
    return this.command(() => this.downloadsApi.action(id, action));
  }

  /** Why the registered origin's offer cannot be force-reinstalled, or null when it can. */
  protected reinstallUnavailable(installation: SourceInstallation): string | null {
    if (!installation.reinstallOffer) {
      return 'sourceManager.forceReinstallUnavailable';
    }

    if (installation.reinstallOffer.compatibilityError === 'SOURCE_NEEDS_NEWER_APP') {
      return this.code(installation.reinstallOffer.compatibilityError);
    }

    return installation.reinstallOffer.compatible ? null : 'sourceManager.forceReinstallIncompatible';
  }

  /** Confirms with both versions and whether the package changed, then replaces the installation. */
  protected async forceReinstall(installation: SourceInstallation) {
    const offer = installation.reinstallOffer;

    if (this.busy() || !offer || !offer.compatible) {
      return;
    }

    const accepted = await this.confirmation.ask(
      {
        header: 'sourceManager.forceReinstall',
        message: offer.hash === installation.hash ? 'sourceManager.forceReinstallSame' : 'sourceManager.forceReinstallChanged',
        params: { name: installation.name, installed: installation.version, offered: offer.version },
        accept: 'sourceManager.confirmReinstall',
        reject: 'sourceManager.keep',
        destructive: offer.version !== installation.version,
      },
      this.destroyRef,
    );

    if (accepted) {
      await this.command(() => this.api.reinstall(installation, offer));
    }
  }

  protected async uninstall(installation: SourceInstallation) {
    if (this.busy()) {
      return;
    }

    const accepted = await this.confirmation.ask(
      {
        header: 'sourceManager.uninstall',
        message: 'sourceManager.uninstallConsequence',
        accept: 'sourceManager.confirmRemoval',
        reject: 'sourceManager.keep',
        destructive: true,
      },
      this.destroyRef,
    );

    if (accepted) {
      await this.command(() => this.api.uninstall(installation));
    }
  }
}
