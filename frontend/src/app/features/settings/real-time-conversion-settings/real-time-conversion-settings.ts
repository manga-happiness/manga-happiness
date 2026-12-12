import { SettingsSection } from '../../../shared/ui/settings-section/settings-section.js';
import { SaveBar } from '../../../shared/ui/save-bar/save-bar.js';
import { CdkDrag, CdkDragHandle, CdkDropList, moveItemInArray, type CdkDragDrop } from '@angular/cdk/drag-drop';
import { LucideChevronDown, LucideGripVertical } from '@lucide/angular';
import { Component, DestroyRef, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { InputNumberModule } from '@openng/optimus-ui/inputnumber';
import { SelectModule } from '@openng/optimus-ui/select';
import { errorMessage } from '../../../core/api/api-errors.js';
import {
  IMAGE_CONVERSION_FORMATS,
  IMAGE_CONVERSION_QUALITY,
  imageQualityValid,
  qualityApplies,
} from '../../../core/api/automation.models.js';
import type { ImageConversionFormat, ImageSourceFormat } from '../../../core/api/automation.models.js';
import { RealTimeConversionApi } from '../../../core/api/real-time-conversion-api.js';
import { IMAGE_CONSUMERS, IMAGE_ORIGINS, REAL_TIME_CONVERSION_SLOTS } from '../../../core/api/real-time-conversion.models.js';
import type { ImageConsumer, ImageOrigin, RealTimeConversionRules } from '../../../core/api/real-time-conversion.models.js';
import { Language } from '../../../core/localization/language.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import {
  consumersInOrder,
  coversAllConsumers,
  newRuleDraft,
  retarget,
  ruleDraft,
  ruleEdit,
  type RealTimeRuleDraft,
} from '../data-access/real-time-conversion.js';
import { ImageEncodingNotes } from '../image-encoding-notes/image-encoding-notes.js';
import { ImageSourceFormats } from '../image-source-formats/image-source-formats.js';

/** The fields of a rule edited directly; the target goes through `retarget`. */
type RulePatch = Partial<{ enabled: boolean; origin: ImageOrigin; quality: number | null }>;

/**
 * The "Imagens" tab of the server settings (administrators): the simultaneous real-time
 * conversions and the ordered list of conversion rules, reordered by dragging or with the up and
 * down buttons. Each rule has its active state, its consumers (with the "Todos" shortcut, which
 * only checks the consumers that exist now), its origin, its target with quality and the
 * "Converter só de" filter, and the notes of the target. The whole list is saved against the
 * revision it was read with; a stale revision reloads the list and says so. Which rules are never
 * used comes only from the server, so the indicator shows the saved list and hides while it changes.
 */
@Component({
  selector: 'app-real-time-conversion-settings',
  imports: [
    SettingsSection,
    SaveBar,
    CdkDrag,
    CdkDragHandle,
    CdkDropList,
    LucideChevronDown,
    LucideGripVertical,
    FormsModule,
    TranslatePipe,
    ButtonModule,
    InputNumberModule,
    SelectModule,
    ImageEncodingNotes,
    ImageSourceFormats,
  ],
  templateUrl: './real-time-conversion-settings.html',
  styleUrl: './real-time-conversion-settings.scss',
})
export class RealTimeConversionSettings {
  private readonly api = inject(RealTimeConversionApi);
  private readonly confirmation = inject(Confirmation);
  private readonly owner = inject(DestroyRef);
  private readonly language = inject(Language);
  private readonly translate = inject(TranslateService);
  private readonly revision = signal<string | null>(null);
  private nextDraft = 0;
  private operation = 0;
  private alive = true;

  protected readonly consumers = IMAGE_CONSUMERS;
  protected readonly qualityRange = IMAGE_CONVERSION_QUALITY;
  protected readonly slotsMin = REAL_TIME_CONVERSION_SLOTS.min;
  protected readonly drafts = signal<RealTimeRuleDraft[]>([]);
  protected readonly slots = signal<number | null>(REAL_TIME_CONVERSION_SLOTS.default);
  protected readonly maxSlots = signal<number>(REAL_TIME_CONVERSION_SLOTS.default);
  /** "Converter também as imagens dentro do CBZ", checked by default. */
  protected readonly convertOpdsArchives = signal(true);
  protected readonly loaded = signal(false);
  protected readonly busy = signal(false);
  protected readonly saved = signal(false);
  /** The list differs from the one the server answered last, so its "not used" flags may be outdated. */
  protected readonly changed = signal(false);
  /** Translation key of the last failed read or save. */
  protected readonly error = signal('');
  protected readonly slotsValid = computed(() => {
    const slots = this.slots();

    return slots !== null && Number.isInteger(slots) && slots >= REAL_TIME_CONVERSION_SLOTS.min && slots <= this.maxSlots();
  });
  protected readonly origins = computed(() => {
    this.language.effective();

    return IMAGE_ORIGINS.map((value) => ({ value, label: String(this.translate.instant(`realTimeConversion.origins.${value}`)) }));
  });
  /** "Não converter" (null) first, then every target. */
  protected readonly targets = computed(() => {
    this.language.effective();

    return [
      { value: null, label: String(this.translate.instant('settings.imageFormat.keep')) },
      ...IMAGE_CONVERSION_FORMATS.map((value) => ({ value, label: String(this.translate.instant(`imageConversion.formats.${value}`)) })),
    ];
  });

  constructor() {
    this.owner.onDestroy(() => (this.alive = false));
    void this.load();
  }

  protected async load() {
    const token = ++this.operation;

    try {
      const result = await this.api.settings();

      if (this.alive && token === this.operation) {
        this.accept(result);
      }
    } catch (error) {
      if (this.alive && token === this.operation) {
        this.error.set(errorMessage(error));
      }
    }
  }

  protected add() {
    this.drafts.update((drafts) => [...drafts, newRuleDraft(`new-${++this.nextDraft}`)]);
    this.edited();
  }

  protected update(key: string, patch: RulePatch) {
    this.edit(key, (draft) => ({ ...draft, ...patch }));
  }

  protected target(key: string, format: ImageConversionFormat | null) {
    this.edit(key, (draft) => retarget(draft, format ?? null));
  }

  protected filter(key: string, sourceFormats: readonly ImageSourceFormat[]) {
    this.edit(key, (draft) => ({ ...draft, sourceFormats: [...sourceFormats], filterFollowsTarget: false }));
  }

  /** "Todos" checks every consumer that exists now; unchecking it clears them. It is never saved. */
  protected allConsumers(key: string, checked: boolean) {
    this.edit(key, (draft) => ({ ...draft, consumers: checked ? [...IMAGE_CONSUMERS] : [] }));
  }

  protected toggleConsumer(key: string, consumer: ImageConsumer, checked: boolean) {
    this.edit(key, (draft) => {
      const others = draft.consumers.filter((value) => value !== consumer);

      return { ...draft, consumers: consumersInOrder(checked ? [...others, consumer] : others) };
    });
  }

  protected coversAll(draft: RealTimeRuleDraft) {
    return coversAllConsumers(draft.consumers);
  }

  protected takesQuality(draft: RealTimeRuleDraft) {
    return qualityApplies(draft.format);
  }

  protected qualityValid(draft: RealTimeRuleDraft) {
    return !qualityApplies(draft.format) || imageQualityValid(draft.quality);
  }

  protected slotLimit(value: number | null) {
    this.slots.set(value);
    this.saved.set(false);
  }

  protected drop(event: CdkDragDrop<RealTimeRuleDraft[]>) {
    this.move(event.previousIndex, event.currentIndex);
  }

  protected move(from: number, to: number) {
    if (to < 0 || to >= this.drafts().length || from === to || this.busy()) return;
    const drafts = [...this.drafts()];

    moveItemInArray(drafts, from, to);
    this.drafts.set(drafts);
    this.edited();
  }

  protected async remove(draft: RealTimeRuleDraft, index: number) {
    const accepted = await this.confirmation.ask(
      {
        header: 'realTimeConversion.removeTitle',
        message: 'realTimeConversion.removeMessage',
        params: { position: index + 1 },
        accept: 'realTimeConversion.remove',
        reject: 'realTimeConversion.cancel',
        destructive: true,
      },
      this.owner,
    );

    if (accepted && !this.busy()) {
      this.drafts.update((drafts) => drafts.filter((row) => row.key !== draft.key));
      this.edited();
    }
  }

  /**
   * Saves the whole list with the revision it was read with. A stale revision (another
   * administrator saved first) reloads the list, dropping these edits, and says so.
   */
  protected async save() {
    const revision = this.revision();
    const slots = this.slots();

    if (
      revision === null ||
      this.busy() ||
      slots === null ||
      !this.slotsValid() ||
      !this.drafts().every((draft) => this.qualityValid(draft))
    ) {
      return;
    }

    const token = ++this.operation;

    this.busy.set(true);
    this.error.set('');
    this.saved.set(false);

    try {
      const result = await this.api.save({
        revision,
        slots,
        rules: this.drafts().map(ruleEdit),
        convertOpdsArchives: this.convertOpdsArchives(),
      });

      if (this.alive && token === this.operation) {
        this.accept(result);
        this.saved.set(true);
      }
    } catch (error) {
      if (!this.alive || token !== this.operation) return;
      this.error.set(errorMessage(error));
    } finally {
      if (this.alive) {
        this.busy.set(false);
      }
    }
  }

  protected archives(checkbox: HTMLInputElement) {
    this.convertOpdsArchives.set(checkbox.checked);
    this.edited();
  }

  private edit(key: string, change: (draft: RealTimeRuleDraft) => RealTimeRuleDraft) {
    this.drafts.update((drafts) => drafts.map((draft) => (draft.key === key ? change(draft) : draft)));
    this.edited();
  }

  private edited() {
    this.saved.set(false);
    this.changed.set(true);
  }

  private accept(result: RealTimeConversionRules) {
    this.revision.set(result.revision);
    this.slots.set(result.slots);
    this.maxSlots.set(result.maxSlots);
    this.convertOpdsArchives.set(result.convertOpdsArchives ?? true);
    this.drafts.set(result.rules.map(ruleDraft));
    this.changed.set(false);
    this.loaded.set(true);
    this.error.set('');
  }
}
