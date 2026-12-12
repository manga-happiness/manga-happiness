import { SettingsSection } from '../../../shared/ui/settings-section/settings-section.js';
import { LucideChevronDown, LucideLoaderCircle } from '@lucide/angular';
import { Component, DestroyRef, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { InputNumberModule } from '@openng/optimus-ui/inputnumber';
import { SelectModule } from '@openng/optimus-ui/select';
import {
  IMAGE_CONVERSION_FORMATS,
  IMAGE_CONVERSION_QUALITY,
  IMAGE_SOURCE_FORMATS,
  imageQualityValid,
  maintenanceActive,
  qualityApplies,
  sourceFormatsInOrder,
} from '../../../core/api/automation.models.js';
import type { ImageConversionFormat, ImageSourceFormat } from '../../../core/api/automation.models.js';
import { LibraryCategories } from '../../../core/library/library-categories.js';
import { Language } from '../../../core/localization/language.js';
import { CategoryMultiSelect } from '../../../shared/ui/category-multi-select/category-multi-select.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { ChapterMaintenanceState } from '../data-access/chapter-maintenance.js';
import { ImageEncodingNotes } from '../image-encoding-notes/image-encoding-notes.js';
import { ImageSourceFormats } from '../image-source-formats/image-source-formats.js';
import { MaintenanceRunProgress } from '../maintenance-run-progress/maintenance-run-progress.js';

/**
 * Converts the images of the downloaded chapters to one format, a maintenance action rather than a
 * saved setting: the target format (chosen each time), the quality (JPEG and WebP only), the
 * "Converter só de" filter and the server categories of the scope (none means every downloaded
 * chapter), with the progress of the current or last run (its format, quality and filter)
 * (and, while one is being converted, the images of the current chapter), updated by the
 * `chapter-maintenance` event, and its cancellation. The state comes from the maintenance tab,
 * which loads it; while the other maintenance runs, the controls are locked and a notice names it.
 */
@Component({
  selector: 'app-image-conversion-settings',
  imports: [
    SettingsSection,
    LucideChevronDown,
    LucideLoaderCircle,
    FormsModule,
    TranslatePipe,
    ButtonModule,
    InputNumberModule,
    SelectModule,
    CategoryMultiSelect,
    ImageEncodingNotes,
    ImageSourceFormats,
    MaintenanceRunProgress,
  ],
  templateUrl: './image-conversion-settings.html',
  styleUrl: './image-conversion-settings.scss',
})
export class ImageConversionSettings {
  protected readonly maintenance = inject(ChapterMaintenanceState);
  protected readonly categories = inject(LibraryCategories);
  private readonly confirmation = inject(Confirmation);
  private readonly destroyRef = inject(DestroyRef);
  private readonly language = inject(Language);
  private readonly translate = inject(TranslateService);

  protected readonly qualityRange = IMAGE_CONVERSION_QUALITY;
  /** No format is chosen until the administrator picks one. */
  protected readonly format = signal<ImageConversionFormat | null>(null);
  protected readonly quality = signal<number | null>(IMAGE_CONVERSION_QUALITY.default);
  /** The "Converter só de" filter; every format by default. */
  protected readonly sourceFormats = signal<readonly ImageSourceFormat[]>([...IMAGE_SOURCE_FORMATS]);
  /** Server categories of the scope; empty means every downloaded chapter. */
  protected readonly categoryIds = signal<readonly string[]>([]);
  protected readonly formats = computed(() => {
    this.language.effective();

    return IMAGE_CONVERSION_FORMATS.map((value) => ({
      value,
      label: String(this.translate.instant(`imageConversion.formats.${value}`)),
    }));
  });
  protected readonly qualityValid = computed(() => imageQualityValid(this.quality()));
  /** PNG takes no quality: the field is disabled and its value is not sent. */
  protected readonly qualityDisabled = computed(() => this.locked() || this.format() === 'PNG');
  /** The current or last image conversion. */
  protected readonly run = this.maintenance.imageFormat;
  /** This section's run holds the maintenance slot (running or cancelling). */
  protected readonly active = computed(() => maintenanceActive(this.run()));
  /** The container conversion holding the slot, which locks this section, or null. */
  protected readonly other = computed(() => {
    const active = this.maintenance.active();

    return active && active.kind !== 'IMAGE_FORMAT' ? active : null;
  });
  /** The start controls are locked while any run holds the slot or an action is being sent. */
  protected readonly locked = computed(() => !this.maintenance.loaded() || !!this.maintenance.active() || !!this.maintenance.busy());
  protected readonly canStart = computed(() => {
    const format = this.format();

    return !this.locked() && format !== null && (!qualityApplies(format) || this.qualityValid());
  });
  /** The filter of the run shown, as format names; a run from before the filter converted every format. */
  protected readonly runSourceFormats = computed(() => {
    this.language.effective();
    const run = this.run();

    if (!run || run.kind !== 'IMAGE_FORMAT') {
      return '';
    }

    const formats = run.sourceFormats === null ? [...IMAGE_SOURCE_FORMATS] : sourceFormatsInOrder(run.sourceFormats);

    return formats.map((format) => String(this.translate.instant(`imageConversion.formats.${format}`))).join(', ');
  });
  /** Translation key of the last failed action of this section. */
  protected readonly error = computed(() => {
    const error = this.maintenance.error();

    return error?.kind === 'IMAGE_FORMAT' ? error.message : '';
  });

  protected async start() {
    const format = this.format();
    const quality = this.quality();

    if (!this.canStart() || format === null) {
      return;
    }

    await this.maintenance.startImageFormat({
      format,
      quality: qualityApplies(format) ? quality : null,
      categoryIds: [...this.categoryIds()],
      sourceFormats: [...this.sourceFormats()],
    });
  }

  protected async cancel() {
    if (!this.active() || this.maintenance.busy()) {
      return;
    }

    const accepted = await this.confirmation.ask(
      {
        header: 'imageConversion.cancelTitle',
        message: 'imageConversion.cancelMessage',
        accept: 'imageConversion.cancelAccept',
        reject: 'imageConversion.cancelReject',
      },
      this.destroyRef,
    );

    if (accepted) {
      await this.maintenance.cancel();
    }
  }
}
