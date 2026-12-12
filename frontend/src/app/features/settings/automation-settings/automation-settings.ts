import { registerPagePart } from '../../../shared/ui/page-form.js';
import { Component, computed, inject, signal } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { AutomationApi } from '../../../core/api/automation-api.js';
import { removalValid } from '../../../core/api/automation.models.js';
import type { AutomaticDownloads, AutomaticRemoval, Readahead } from '../../../core/api/automation.models.js';
import { errorMessage } from '../../../core/api/api-errors.js';
import { DownloadSettings } from '../download-settings/download-settings.js';
import { ReadaheadSettings } from '../readahead-settings/readahead-settings.js';
import { RemovalSettings } from '../removal-settings/removal-settings.js';

interface DownloadAutomation {
  downloads: AutomaticDownloads;
  readahead: Readahead;
  removal: AutomaticRemoval;
}

@Component({
  selector: 'app-automation-settings',
  imports: [TranslatePipe, DownloadSettings, ReadaheadSettings, RemovalSettings],
  templateUrl: './automation-settings.html',
  styleUrl: './automation-settings.scss',
})
export class AutomationSettings {
  private readonly api = inject(AutomationApi);
  protected readonly downloads = signal<AutomaticDownloads | null>(null);
  protected readonly readahead = signal<Readahead | null>(null);
  protected readonly removal = signal<AutomaticRemoval | null>(null);
  protected readonly loadError = signal('');
  protected readonly loaded = signal(false);
  protected readonly valid = computed(() => {
    const removal = this.removal();

    return !!removal && removalValid(removal);
  });

  constructor() {
    registerPagePart(
      this.loaded,
      () => this.draft(),
      (value: DownloadAutomation) => this.confirm(value),
    );
    void this.load();
  }

  protected async load() {
    this.loadError.set('');

    try {
      const [downloads, readahead, removal] = await Promise.all([this.api.downloads(), this.api.readahead(), this.api.removal()]);

      this.confirm({ downloads, readahead, removal });
    } catch (error) {
      this.loadError.set(errorMessage(error));
    }
  }

  private confirm({ downloads, readahead, removal }: DownloadAutomation) {
    this.downloads.set(downloads);
    this.readahead.set(readahead);
    this.removal.set(removal);
    this.loaded.set(true);
  }

  private draft() {
    const downloads = this.downloads();
    const readahead = this.readahead();
    const removal = this.removal();

    if (!downloads || !readahead || !removal || !this.valid()) {
      return null;
    }

    const { downloadNew, skipDuplicates, rule } = downloads;
    const { afterMarkedRead, afterReading, offset, users, trackerMayRemove, removeUnavailable } = removal;

    return {
      downloads: { downloadNew, skipDuplicates, rule },
      readahead: { count: readahead.count, includeOnline: readahead.includeOnline, skipRead: readahead.skipRead, rule: readahead.rule },
      removal: { afterMarkedRead, afterReading, offset, users, trackerMayRemove, removeUnavailable, rule: removal.rule },
    };
  }
}
