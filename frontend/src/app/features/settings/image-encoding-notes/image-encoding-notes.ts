import { Component, computed, input } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { WEBP_MAX_DIMENSION } from '../../../core/api/automation.models.js';
import type { ImageConversionFormat } from '../../../core/api/automation.models.js';
import { UiNumber } from '../../../shared/presentation/ui-number.js';

/**
 * The notes and recommendation of a conversion target, shared by "Como salvar", the image format
 * maintenance and each real-time conversion rule: the quality help (hidden for PNG, which has no
 * quality), the recommendation of the chosen target (JPEG, WebP or PNG), the notice about the WebP
 * size limit and JPEG pages that may grow only while WebP is chosen, and the notice that PNG only
 * grows images that were already lossy only while PNG is chosen.
 */
@Component({
  imports: [TranslatePipe, UiNumber],
  selector: 'app-image-encoding-notes',
  styleUrl: './image-encoding-notes.scss',
  templateUrl: './image-encoding-notes.html',
})
export class ImageEncodingNotes {
  /** The chosen target; null means no conversion ("Não converter") or none chosen yet. */
  readonly format = input<ImageConversionFormat | null>(null);
  /** Id of the quality help, for the quality field's `aria-describedby`. */
  readonly helpId = input.required<string>();
  protected readonly webpLimit = WEBP_MAX_DIMENSION;
  /** The quality help is hidden only for PNG, which takes no quality. */
  protected readonly qualityHelp = computed(() => this.format() !== 'PNG');
  /** Translation key of the chosen target's recommendation, or null without a target. */
  protected readonly recommendation = computed(() => {
    const format = this.format();

    return format === null ? null : `imageConversion.recommendations.${format}`;
  });
  /** The WebP notice is shown only while WebP is the chosen format. */
  protected readonly webp = computed(() => this.format() === 'WEBP');
  /** The PNG notice is shown only while PNG is the chosen format. */
  protected readonly png = computed(() => this.format() === 'PNG');
}
