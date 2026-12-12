import { SettingsSection } from '../../../shared/ui/settings-section/settings-section.js';
import { LucideChevronDown, LucideLoaderCircle } from '@lucide/angular';
import { Component, DestroyRef, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { SelectModule } from '@openng/optimus-ui/select';
import { CONTAINER_TARGETS, maintenanceActive } from '../../../core/api/automation.models.js';
import type { ContainerTarget } from '../../../core/api/automation.models.js';
import { LibraryCategories } from '../../../core/library/library-categories.js';
import { Language } from '../../../core/localization/language.js';
import { CategoryMultiSelect } from '../../../shared/ui/category-multi-select/category-multi-select.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { ChapterMaintenanceState } from '../data-access/chapter-maintenance.js';
import { MaintenanceRunProgress } from '../maintenance-run-progress/maintenance-run-progress.js';

/**
 * Converts the downloaded chapters to one container, CBZ or a folder of images, a maintenance
 * action rather than a saved setting (the global "Save as CBZ" setting stays as it is): the target
 * (chosen each time) and the server categories of the scope (none means every downloaded chapter),
 * with the progress of the current or last run (and, while one is being converted, the files of
 * the current chapter), updated by the `chapter-maintenance` event, and its cancellation. The
 * state comes from the maintenance tab, which loads it; while the image format conversion runs,
 * the controls are locked and a notice names it.
 */
@Component({
  imports: [
    SettingsSection,
    LucideChevronDown,
    LucideLoaderCircle,
    FormsModule,
    TranslatePipe,
    ButtonModule,
    SelectModule,
    CategoryMultiSelect,
    MaintenanceRunProgress,
  ],
  selector: 'app-container-conversion-settings',
  styleUrl: './container-conversion-settings.scss',
  templateUrl: './container-conversion-settings.html',
})
export class ContainerConversionSettings {
  protected readonly maintenance = inject(ChapterMaintenanceState);
  protected readonly categories = inject(LibraryCategories);
  private readonly confirmation = inject(Confirmation);
  private readonly destroyRef = inject(DestroyRef);
  private readonly language = inject(Language);
  private readonly translate = inject(TranslateService);

  /** No target is chosen until the administrator picks one. */
  protected readonly target = signal<ContainerTarget | null>(null);
  /** Server categories of the scope; empty means every downloaded chapter. */
  protected readonly categoryIds = signal<readonly string[]>([]);
  protected readonly targets = computed(() => {
    this.language.effective();

    return CONTAINER_TARGETS.map((value) => ({
      value,
      label: String(this.translate.instant(`containerConversion.targets.${value}`)),
    }));
  });
  /** The current or last container conversion. */
  protected readonly run = this.maintenance.container;
  /** This section's run holds the maintenance slot (running or cancelling). */
  protected readonly active = computed(() => maintenanceActive(this.run()));
  /** The image format conversion holding the slot, which locks this section, or null. */
  protected readonly other = computed(() => {
    const active = this.maintenance.active();

    return active && active.kind !== 'CONTAINER' ? active : null;
  });
  /** The start controls are locked while any run holds the slot or an action is being sent. */
  protected readonly locked = computed(() => !this.maintenance.loaded() || !!this.maintenance.active() || !!this.maintenance.busy());
  protected readonly canStart = computed(() => !this.locked() && this.target() !== null);
  /** Translation key of the last failed action of this section. */
  protected readonly error = computed(() => {
    const error = this.maintenance.error();

    return error?.kind === 'CONTAINER' ? error.message : '';
  });

  protected async start() {
    const target = this.target();

    if (!this.canStart() || target === null) {
      return;
    }

    await this.maintenance.startContainer({ target, categoryIds: [...this.categoryIds()] });
  }

  protected async cancel() {
    if (!this.active() || this.maintenance.busy()) {
      return;
    }

    const accepted = await this.confirmation.ask(
      {
        header: 'containerConversion.cancelTitle',
        message: 'containerConversion.cancelMessage',
        accept: 'containerConversion.cancelAccept',
        reject: 'containerConversion.cancelReject',
        destructive: true,
      },
      this.destroyRef,
    );

    if (accepted) {
      await this.maintenance.cancel();
    }
  }
}
