import { SettingsSection } from '../../../shared/ui/settings-section/settings-section.js';
import { registerPagePart } from '../../../shared/ui/page-form.js';
import { Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { CatalogApi } from '../../../core/api/catalog-api.js';
import type { CatalogCacheSettings } from '../../../core/api/catalog.models.js';
import { errorMessage } from '../../../core/api/api-errors.js';

@Component({
  selector: 'app-catalog-cache-settings',
  imports: [SettingsSection, FormsModule, TranslatePipe],
  templateUrl: './catalog-cache-settings.html',
  styleUrl: './catalog-cache-settings.scss',
})
export class CatalogCacheSettingsSection {
  private readonly api = inject(CatalogApi);
  protected readonly cache = signal<CatalogCacheSettings>({ searchTtlMinutes: 30, detailsTtlMinutes: 30 });
  protected readonly cacheError = signal('');
  protected readonly loaded = signal(false);
  protected readonly error = signal('');

  constructor() {
    registerPagePart(
      this.loaded,
      () => this.draft(),
      ({ cache }: { cache: CatalogCacheSettings }) => this.cache.set(cache),
    );
    void this.load();
  }

  protected async load() {
    this.error.set('');

    try {
      this.cache.set(await this.api.cacheSettings());
      this.loaded.set(true);
    } catch (error) {
      this.error.set(errorMessage(error));
    }
  }

  protected ttl(key: keyof CatalogCacheSettings, value: number) {
    this.cache.update((current) => ({ ...current, [key]: value }));
  }

  private draft() {
    const cache = this.cache();
    const valid = Object.values(cache).every((value) => Number.isSafeInteger(value) && value > 0 && value <= 153_722_867_280_912);

    this.cacheError.set(valid ? '' : 'catalog.positive');

    return valid ? { cache } : null;
  }
}
