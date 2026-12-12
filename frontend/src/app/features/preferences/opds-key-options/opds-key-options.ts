import { LucideChevronDown } from '@lucide/angular';
import { Component, computed, inject, input, output } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { MultiSelectModule } from '@openng/optimus-ui/multiselect';
import { SelectModule } from '@openng/optimus-ui/select';
import { CBZ_MEDIA_TYPES } from '../../../core/api/reading-api-keys.models.js';
import type { OpdsAutomationChoice, OpdsKeyOptions, ReadingApiKey } from '../../../core/api/reading-api-keys.models.js';
import { Language } from '../../../core/localization/language.js';

/**
 * The OPDS options of one key: recording stream progress, marking chapters read on a whole download,
 * the reading state in titles, the CBZ media type and which automations its reading triggers. The
 * automations list shows only the items the user's role and tracker connections offer, and only while
 * the key records progress or marks downloads read; it is hidden when nothing is offered. Each change
 * is emitted whole into the page draft; items hidden from the user stay as the server stored them.
 */
@Component({
  imports: [LucideChevronDown, FormsModule, MultiSelectModule, SelectModule, TranslatePipe],
  selector: 'app-opds-key-options',
  styleUrl: './opds-key-options.scss',
  templateUrl: './opds-key-options.html',
})
export class OpdsKeyOptionsEditor {
  readonly key = input.required<ReadingApiKey>();
  /** The automations the user may choose. */
  readonly choices = input<readonly OpdsAutomationChoice[]>([]);
  readonly disabled = input(false);
  readonly changed = output<OpdsKeyOptions>();
  private readonly language = inject(Language);
  private readonly translate = inject(TranslateService);

  protected readonly options = computed(() => this.key().opds);
  protected readonly idPrefix = computed(() => `opds-${this.key().id}`);
  protected readonly mediaTypes = computed(() => {
    this.language.effective();

    return CBZ_MEDIA_TYPES.map((value) => ({ value, label: String(this.translate.instant(`apiKeys.opds.cbz.${value}`)) }));
  });
  protected readonly automationOptions = computed(() => {
    this.language.effective();

    return this.choices().map((choice) => ({
      value: choice.id,
      label:
        choice.kind === 'tracker'
          ? String(
              this.translate.instant('apiKeys.opds.automation.tracker', {
                provider: choice.provider ?? '',
                account: choice.accountName ?? '',
              }),
            )
          : String(this.translate.instant(`apiKeys.opds.automation.${choice.kind}`)),
    }));
  });
  protected readonly chosen = computed(() => {
    const offered = new Set(this.choices().map((choice) => choice.id));

    return this.options().automations.filter((id) => offered.has(id));
  });
  /** The automations matter only when OPDS reading records something. */
  protected readonly showAutomations = computed(
    () => this.automationOptions().length > 0 && (this.options().recordProgress || this.options().markReadOnDownload),
  );

  protected set<K extends keyof OpdsKeyOptions>(name: K, value: OpdsKeyOptions[K]): void {
    this.changed.emit({ ...this.options(), [name]: value });
  }

  protected toggle(name: 'recordProgress' | 'markReadOnDownload' | 'titleState', checkbox: HTMLInputElement): void {
    this.set(name, checkbox.checked);
  }

  protected selectAutomations(value: readonly string[] | null): void {
    this.set('automations', [...(value ?? [])]);
  }
}
