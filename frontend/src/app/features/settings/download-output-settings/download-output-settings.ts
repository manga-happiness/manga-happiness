import { SettingsSection } from '../../../shared/ui/settings-section/settings-section.js';
import { registerPagePart } from '../../../shared/ui/page-form.js';
import { LucideChevronDown } from '@lucide/angular';
import { Component, computed, inject, signal } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { InputNumberModule } from '@openng/optimus-ui/inputnumber';
import { SelectModule } from '@openng/optimus-ui/select';
import {
  IMAGE_CONVERSION_FORMATS,
  IMAGE_CONVERSION_QUALITY,
  IMAGE_SOURCE_FORMATS,
  imageQualityValid,
  qualityApplies,
} from '../../../core/api/automation.models.js';
import type { ImageConversionFormat, ImageSourceFormat } from '../../../core/api/automation.models.js';
import { DownloadsApi } from '../../../core/api/downloads-api.js';
import { errorMessage } from '../../../core/api/api-errors.js';
import type { DownloadSettings } from '../../../core/api/downloads.models.js';
import { ImageEncodingNotes } from '../image-encoding-notes/image-encoding-notes.js';
import { ImageSourceFormats } from '../image-source-formats/image-source-formats.js';

type DownloadSettingsForm = Omit<DownloadSettings, 'imageQuality'> & { imageQuality: number | null };

@Component({
  selector: 'app-download-output-settings',
  imports: [
    SettingsSection,
    LucideChevronDown,
    TranslatePipe,
    FormsModule,
    InputNumberModule,
    SelectModule,
    ImageEncodingNotes,
    ImageSourceFormats,
  ],
  templateUrl: './download-output-settings.html',
  styleUrl: './download-output-settings.scss',
})
export class DownloadOutputSettings {
  private readonly downloadsApi = inject(DownloadsApi);
  private readonly translate = inject(TranslateService);
  /** Labels of the conversion choices, translated again whenever the interface language changes. */
  private readonly imageFormatLabels = toSignal(
    this.translate.stream(['settings.imageFormat.keep', ...IMAGE_CONVERSION_FORMATS.map((value) => `imageConversion.formats.${value}`)]),
    { initialValue: {} as Record<string, string> },
  );
  protected readonly form = signal<DownloadSettingsForm>({
    maxSources: 2,
    maxPages: 4,
    splitTargetHeightPx: 4096,
    saveAsCbz: true,
    splitTallImages: true,
    imageFormat: null,
    imageQuality: IMAGE_CONVERSION_QUALITY.default,
    sourceFormats: [...IMAGE_SOURCE_FORMATS],
  });
  protected readonly formError = signal('');
  protected readonly qualityRange = IMAGE_CONVERSION_QUALITY;
  /** "NÃ£o converter" (null) first, then every format a conversion can write. */
  protected readonly imageFormats = computed(() => {
    const labels = this.imageFormatLabels() as Record<string, unknown>;
    const label = (key: string) => String(labels[key] ?? key);

    return [
      { value: null, label: label('settings.imageFormat.keep') },
      ...IMAGE_CONVERSION_FORMATS.map((value) => ({ value, label: label(`imageConversion.formats.${value}`) })),
    ];
  });
  /** The quality is checked even while no conversion or PNG is chosen, because the server keeps it. */
  protected readonly qualityValid = computed(() => imageQualityValid(this.form().imageQuality));
  /** Only JPEG and WebP take a quality: it stays disabled for "NÃ£o converter" and PNG. */
  protected readonly qualityDisabled = computed(() => !qualityApplies(this.form().imageFormat));
  protected readonly loaded = signal(false);
  protected readonly error = signal('');

  constructor() {
    registerPagePart(
      this.loaded,
      () => this.draft(),
      ({ output }: { output: DownloadSettings }) => this.form.set(output),
    );
    void this.load();
  }

  protected async load() {
    this.error.set('');

    try {
      const settings = await this.downloadsApi.settings();

      this.form.set(settings);
      this.loaded.set(true);
    } catch (error) {
      this.error.set(errorMessage(error));
    }
  }

  protected number(key: 'maxSources' | 'maxPages' | 'splitTargetHeightPx', value: number) {
    this.form.update((current) => ({ ...current, [key]: value }));
  }

  protected boolean(key: 'saveAsCbz' | 'splitTallImages', value: boolean) {
    this.form.update((current) => ({ ...current, [key]: value }));
  }

  /** Chooses the target; an empty filter (possible only without a conversion) starts again with every format. */
  protected imageFormat(value: ImageConversionFormat | null) {
    this.form.update((current) => ({
      ...current,
      imageFormat: value ?? null,
      sourceFormats: value && !current.sourceFormats.length ? [...IMAGE_SOURCE_FORMATS] : current.sourceFormats,
    }));
  }

  protected sourceFormats(value: readonly ImageSourceFormat[]) {
    this.form.update((current) => ({ ...current, sourceFormats: [...value] }));
  }

  protected imageQuality(value: number | null) {
    this.form.update((current) => ({ ...current, imageQuality: value }));
  }

  private draft() {
    const form = this.form();
    const valid = [form.maxSources, form.maxPages, form.splitTargetHeightPx].every((value) => Number.isInteger(value) && value > 0);

    this.formError.set(valid ? '' : 'settings.positive');

    return valid && this.qualityValid() && form.imageQuality !== null ? { output: form } : null;
  }
}
