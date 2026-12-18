import { SettingsSection } from '../../../shared/ui/settings-section/settings-section.js';
import { registerPagePart } from '../../../shared/ui/page-form.js';
import { Component, DestroyRef, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { ChapterImportApi } from '../../../core/api/chapter-import-api.js';
import { GIB, IMPORT_SETTINGS_BOUNDS, validImportSettings } from '../../../core/api/chapter-import.models.js';
import type { ImportSettings } from '../../../core/api/chapter-import.models.js';
import { errorMessage } from '../../../core/api/api-errors.js';

/** The form of the import limits: sizes are edited in GB (1 GB = 1024³ bytes) and saved in bytes. */
export interface ImportLimitsForm {
  fileGb: number;
  sessionGb: number;
  files: number;
  /** The space every pending import (drafts and the queue) shares. */
  pendingGb: number;
}

const gigabytes = (bytes: number) => Math.round((bytes / GIB) * 1000) / 1000;

export function toForm(settings: ImportSettings): ImportLimitsForm {
  return {
    fileGb: gigabytes(settings.maxFileBytes),
    sessionGb: gigabytes(settings.maxSessionBytes),
    files: settings.maxFiles,
    pendingGb: gigabytes(settings.maxPendingBytes),
  };
}

export function fromForm(form: ImportLimitsForm): ImportSettings {
  return {
    maxFileBytes: Math.round(form.fileGb * GIB),
    maxSessionBytes: Math.round(form.sessionGb * GIB),
    maxFiles: form.files,
    maxPendingBytes: Math.round(form.pendingGb * GIB),
  };
}

/**
 * Server settings section with the upload limits of the chapter import, per file, per import, in
 * files and for the space every pending import shares.
 */
@Component({
  selector: 'app-import-settings',
  imports: [SettingsSection, FormsModule, TranslatePipe],
  templateUrl: './import-settings.html',
  styleUrl: './import-settings.scss',
})
export class ImportSettingsSection {
  private readonly api = inject(ChapterImportApi);
  private readonly reads = new AbortController();
  protected readonly bounds = {
    maxFileGb: IMPORT_SETTINGS_BOUNDS.maxFileBytes / GIB,
    maxSessionGb: IMPORT_SETTINGS_BOUNDS.maxSessionBytes / GIB,
    maxFiles: IMPORT_SETTINGS_BOUNDS.maxFiles,
  };
  protected readonly form = signal<ImportLimitsForm | null>(null);
  protected readonly valid = computed(() => {
    const imports = this.draft();

    return imports !== null && validImportSettings(imports);
  });
  protected readonly error = signal('');
  private operation = 0;
  private confirmed: ImportSettings | null = null;

  constructor() {
    inject(DestroyRef).onDestroy(() => {
      this.operation++;
      this.reads.abort();
    });
    registerPagePart(
      () => this.form() !== null,
      () => {
        const imports = this.draft();

        return imports && validImportSettings(imports) ? { imports } : null;
      },
      ({ imports }: { imports: ImportSettings }) => this.confirm(imports),
    );
    void this.load();
  }

  protected async load() {
    const token = ++this.operation;

    this.error.set('');

    try {
      const settings = await this.api.settings(this.reads.signal);

      if (token === this.operation) {
        this.confirm(settings);
      }
    } catch (error) {
      if (token === this.operation) {
        this.error.set(errorMessage(error));
      }
    }
  }

  protected change(field: keyof ImportLimitsForm, value: unknown) {
    const current = this.form();

    if (current) {
      this.form.set({ ...current, [field]: Number(value) });
    }
  }

  private confirm(settings: ImportSettings) {
    this.confirmed = settings;
    this.form.set(toForm(settings));
  }

  private draft() {
    const form = this.form();
    const confirmed = this.confirmed;

    if (!form || !confirmed) return null;

    const displayed = toForm(confirmed);
    const values = fromForm(form);

    return {
      ...values,
      maxFileBytes: form.fileGb === displayed.fileGb ? confirmed.maxFileBytes : values.maxFileBytes,
      maxSessionBytes: form.sessionGb === displayed.sessionGb ? confirmed.maxSessionBytes : values.maxSessionBytes,
      maxPendingBytes: form.pendingGb === displayed.pendingGb ? confirmed.maxPendingBytes : values.maxPendingBytes,
    };
  }
}
