import { SettingsSection } from '../../../shared/ui/settings-section/settings-section.js';
import { Component, DestroyRef, inject } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { UiBytes } from '../../../shared/presentation/ui-bytes.js';
import { UiNumber } from '../../../shared/presentation/ui-number.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { StorageUsage } from '../data-access/storage-usage.js';
import type { StorageKind } from '../data-access/storage-usage.js';

/** Settings section with the space used by covers, chapter thumbnails and chapters and their confirmed bulk removal. */
@Component({
  imports: [SettingsSection, TranslatePipe, UiBytes, UiNumber],
  providers: [StorageUsage],
  selector: 'app-storage-settings',
  styleUrl: './storage-settings.scss',
  templateUrl: './storage-settings.html',
})
export class StorageSettings {
  protected readonly storage = inject(StorageUsage);
  private readonly confirmation = inject(Confirmation);
  private readonly destroyRef = inject(DestroyRef);
  protected readonly kinds: StorageKind[] = ['covers', 'thumbnails', 'chapters'];

  constructor() {
    void this.storage.load();
  }

  protected async ask(kind: StorageKind) {
    if (this.storage.running()) {
      return;
    }

    const accepted = await this.confirmation.ask(
      {
        header: `storage.${kind}.confirmTitle`,
        message: `storage.${kind}.consequence`,
        accept: `storage.${kind}.confirm`,
        reject: 'storage.keep',
        destructive: true,
      },
      this.destroyRef,
    );

    if (accepted && !this.storage.running()) {
      await this.storage.delete(kind);
    }
  }
}
