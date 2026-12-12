import { LucideEye, LucideEyeOff, LucideLoaderCircle } from '@lucide/angular';
import { NgTemplateOutlet } from '@angular/common';
import { Component, DestroyRef, computed, effect, inject, input, output, signal, untracked } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import type { OverlayOptions } from '@openng/optimus-ui/api';
import { SelectModule } from '@openng/optimus-ui/select';
import { errorMessage } from '../../../core/api/api-errors.js';
import type { WorkNsfw as Classification } from '../../../core/api/catalog.models.js';
import { NsfwApi } from '../../../core/api/nsfw-api.js';
import { Language } from '../../../core/localization/language.js';

export const WORK_NSFW_CHOICES: readonly Classification[] = ['YES', 'NO', 'INHERIT'];

/**
 * The NSFW classification of a library work, as one control of the work page's control row (same
 * size as the category selectors and the trackers button). Everyone sees whether the work is NSFW;
 * curators and administrators ([editable]) choose Yes, No or inherit from the source, saved as soon
 * as it is chosen. It never blocks opening the work. A classification another write changed first
 * is reported and the page loads it again.
 */
@Component({
  selector: 'app-work-nsfw',
  imports: [LucideEye, LucideEyeOff, LucideLoaderCircle, NgTemplateOutlet, FormsModule, TranslatePipe, SelectModule],
  templateUrl: './work-nsfw.html',
  styleUrl: './work-nsfw.scss',
})
export class WorkNsfw {
  readonly libraryId = input.required<string>();
  /** The work's own classification. */
  readonly classification = input<Classification>('INHERIT');
  /** Whether the work is NSFW now. */
  readonly nsfw = input(false);
  readonly editable = input(false);
  readonly saved = output<{ classification: Classification; nsfw: boolean }>();
  /** Another write changed the classification first; the page loads the work again. */
  readonly stale = output<void>();
  private readonly api = inject(NsfwApi);
  private readonly language = inject(Language);
  private readonly translate = inject(TranslateService);
  /** Translated labels, so each option is named for assistive technology too. */
  protected readonly choices = computed(() => {
    this.language.effective();

    return WORK_NSFW_CHOICES.map((value) => ({ value, label: String(this.translate.instant(`nsfw.work.choices.${value}`)) }));
  });
  protected readonly choice = signal<Classification>('INHERIT');
  protected readonly saving = signal(false);
  protected readonly error = signal('');
  protected readonly effective = computed(() => (this.nsfw() ? 'nsfw.work.isNsfw' : 'nsfw.work.isNotNsfw'));
  protected readonly overlay: OverlayOptions = { responsive: { breakpoint: '760px', direction: 'bottom' } };
  private operation = 0;

  constructor() {
    inject(DestroyRef).onDestroy(() => this.operation++);
    effect(() => {
      const classification = this.classification();

      this.libraryId();
      untracked(() => {
        this.operation++;
        this.choice.set(classification);
        this.saving.set(false);
      });
    });
  }

  protected async choose(value: Classification) {
    const expected = this.classification();

    this.choice.set(value);

    if (value === expected || this.saving()) {
      return;
    }

    const operation = ++this.operation;

    this.saving.set(true);
    this.error.set('');

    try {
      const result = await this.api.classify(this.libraryId(), expected, value);

      if (operation === this.operation) {
        this.saved.emit({ classification: result.value, nsfw: result.nsfw });
      }
    } catch (error) {
      if (operation !== this.operation) return;

      this.choice.set(expected);

      if (error instanceof HttpErrorResponse && error.status === 409) {
        this.error.set('nsfw.work.conflict');
        this.stale.emit();
      } else {
        this.error.set(errorMessage(error));
      }
    } finally {
      if (operation === this.operation) this.saving.set(false);
    }
  }
}
