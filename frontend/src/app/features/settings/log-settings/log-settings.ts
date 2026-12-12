import { SettingsSection } from '../../../shared/ui/settings-section/settings-section.js';
import { SaveBar } from '../../../shared/ui/save-bar/save-bar.js';
import { Component, DestroyRef, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { errorMessage } from '../../../core/api/api-errors.js';
import { LogsApi } from '../../../core/api/logs-api.js';
import { LOG_BUFFER_MAX, LOG_BUFFER_MIN, validBufferSize } from '../../../core/api/logs.models.js';

/** Server settings section with the size of the in-memory log buffer, in MiB. */
@Component({
  selector: 'app-log-settings',
  imports: [SettingsSection, SaveBar, FormsModule, TranslatePipe, ButtonModule],
  templateUrl: './log-settings.html',
  styleUrl: './log-settings.scss',
})
export class LogSettingsSection {
  private readonly api = inject(LogsApi);
  protected readonly min = LOG_BUFFER_MIN;
  protected readonly max = LOG_BUFFER_MAX;
  protected readonly size = signal<number | null>(null);
  /** The typed size is one the server accepts. */
  protected readonly valid = computed(() => {
    const size = this.size();

    return size !== null && validBufferSize(size);
  });
  protected readonly busy = signal(false);
  protected readonly error = signal('');
  protected readonly saved = signal(false);
  private operation = 0;

  constructor() {
    inject(DestroyRef).onDestroy(() => this.operation++);
    void this.load();
  }

  protected async load() {
    const token = ++this.operation;

    this.error.set('');

    try {
      const settings = await this.api.settings();

      if (token === this.operation) {
        this.size.set(settings.bufferMegabytes);
      }
    } catch (error) {
      if (token === this.operation) {
        this.error.set(errorMessage(error));
      }
    }
  }

  protected change(value: unknown) {
    this.size.set(value === '' || value === null ? Number.NaN : Number(value));
    this.saved.set(false);
  }

  protected async save() {
    const size = this.size();

    if (this.busy() || size === null || !this.valid()) {
      return;
    }

    const token = ++this.operation;

    this.busy.set(true);
    this.error.set('');
    this.saved.set(false);

    try {
      const settings = await this.api.saveSettings(size);

      if (token === this.operation) {
        this.size.set(settings.bufferMegabytes);
        this.saved.set(true);
      }
    } catch (error) {
      if (token === this.operation) {
        this.error.set(errorMessage(error));
      }
    } finally {
      if (token === this.operation) {
        this.busy.set(false);
      }
    }
  }
}
