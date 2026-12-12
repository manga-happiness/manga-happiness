import { LucideChevronDown } from '@lucide/angular';
import { Component, computed, inject, input, model } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { MultiSelectModule } from '@openng/optimus-ui/multiselect';
import { IMAGE_SOURCE_FORMATS, sourceFormatsInOrder } from '../../../core/api/automation.models.js';
import type { ImageConversionFormat, ImageSourceFormat } from '../../../core/api/automation.models.js';
import { Language } from '../../../core/localization/language.js';

/**
 * The "Converter só de" filter shared by "Como salvar", the image format maintenance and each
 * real-time conversion rule: the source formats whose images are converted (JPEG, PNG, GIF, WebP
 * and AVIF). It is disabled while no target is chosen ("Não converter"), when it does not apply.
 */
@Component({
  imports: [LucideChevronDown, FormsModule, MultiSelectModule, TranslatePipe],
  selector: 'app-image-source-formats',
  styleUrl: './image-source-formats.scss',
  templateUrl: './image-source-formats.html',
})
export class ImageSourceFormats {
  /** Id of the field's label and hint, unique in the page. */
  readonly fieldId = input.required<string>();
  /** The chosen target; null ("Não converter") disables the filter. */
  readonly target = input<ImageConversionFormat | null>(null);
  /** Locks the filter besides the target, while the owner sends or a run holds the slot. */
  readonly locked = input(false);
  readonly selected = model<readonly ImageSourceFormat[]>([...IMAGE_SOURCE_FORMATS]);
  private readonly language = inject(Language);
  private readonly translate = inject(TranslateService);

  protected readonly disabled = computed(() => this.locked() || this.target() === null);
  protected readonly options = computed(() => {
    this.language.effective();

    return IMAGE_SOURCE_FORMATS.map((value) => ({ value, label: String(this.translate.instant(`imageConversion.formats.${value}`)) }));
  });

  protected select(value: readonly string[] | null): void {
    this.selected.set(sourceFormatsInOrder(value));
  }
}
