import { Component, inject } from '@angular/core';
import { LibraryCategories } from '../../../core/library/library-categories.js';
import { ContainerConversionSettings } from '../container-conversion-settings/container-conversion-settings.js';
import { ChapterMaintenanceState } from '../data-access/chapter-maintenance.js';
import { ImageConversionSettings } from '../image-conversion-settings/image-conversion-settings.js';

/**
 * The chapter maintenances of the maintenance tab: the image format conversion and the container
 * conversion, which share one `ChapterMaintenanceState` (only one maintenance runs at a time), read
 * once here together with the server categories both sections scope by.
 */
@Component({
  imports: [ImageConversionSettings, ContainerConversionSettings],
  providers: [ChapterMaintenanceState],
  selector: 'app-chapter-maintenance-settings',
  styleUrl: './chapter-maintenance-settings.scss',
  templateUrl: './chapter-maintenance-settings.html',
})
export class ChapterMaintenanceSettings {
  private readonly maintenance = inject(ChapterMaintenanceState);
  private readonly categories = inject(LibraryCategories);

  constructor() {
    void this.maintenance.load();
    void this.categories.reload().catch(() => undefined);
  }
}
