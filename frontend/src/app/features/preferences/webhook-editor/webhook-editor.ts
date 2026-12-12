import { LucideLoaderCircle, LucidePlus, LucideTrash } from '@lucide/angular';
import { Component, computed, effect, input, output, signal, untracked } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { ToggleSwitchModule } from '@openng/optimus-ui/toggleswitch';
import type { Category } from '../../../core/api/categories.models.js';
import type { RenderedRequest, Webhook, WebhookEvent, WebhookForm, WebhookPreset } from '../../../core/api/webhooks.models.js';
import { WEBHOOK_EVENTS, WEBHOOK_METHODS, WEBHOOK_PRESETS, WEBHOOK_VARIABLES, webhookPreset } from '../../../core/api/webhooks.models.js';
import { CategoryRuleEditor } from '../../../shared/ui/category-rule-editor/category-rule-editor.js';
import { PasswordField } from '../../../shared/ui/password-field/password-field.js';
import { SettingsSection } from '../../../shared/ui/settings-section/settings-section.js';

/**
 * Edits one webhook on its own subpage: request templates, header values (shown, with a button to
 * hide them), events and categories, with a preview and, once saved, a real test request. The
 * subpage's save bar writes it through [submit]; nothing is saved on Enter or while editing.
 */
@Component({
  selector: 'app-webhook-editor',
  imports: [
    LucideLoaderCircle,
    LucidePlus,
    LucideTrash,
    FormsModule,
    TranslatePipe,
    ButtonModule,
    ToggleSwitchModule,
    CategoryRuleEditor,
    PasswordField,
    SettingsSection,
  ],
  templateUrl: './webhook-editor.html',
  styleUrl: './webhook-editor.scss',
})
export class WebhookEditor {
  /** The saved webhook, or null for a new one. */
  readonly webhook = input<Webhook | null>(null);
  readonly categories = input.required<readonly Category[]>();
  readonly busy = input<string | null>(null);
  readonly preview = input<RenderedRequest | null>(null);
  readonly saved = output<WebhookForm>();
  readonly previewed = output<{ form: WebhookForm; event: WebhookEvent }>();
  readonly tested = output<WebhookEvent>();
  protected readonly events = WEBHOOK_EVENTS;
  protected readonly methods = WEBHOOK_METHODS;
  protected readonly presets = WEBHOOK_PRESETS;
  /** The webhook being written, saved only by [save]. */
  protected readonly form = signal<WebhookForm>(webhookPreset('blank'));
  protected readonly sampleEvent = signal<WebhookEvent>('chapters.discovered');
  protected readonly variables = computed(() => WEBHOOK_VARIABLES[this.sampleEvent()].map((name) => `{{${name}}}`));
  protected readonly sendsBody = computed(() => this.form().body !== null);
  /** Whether the form can be saved: a name, an address and named headers. */
  readonly valid = computed(() => {
    const form = this.form();

    return form.name.trim().length > 0 && form.url.trim().length > 0 && form.headers.every((header) => header.name.trim().length > 0);
  });

  constructor() {
    effect(() => {
      const webhook = this.webhook();

      untracked(() => {
        this.form.set(webhook ? { ...webhook, headers: webhook.headers.map((header) => ({ ...header })) } : webhookPreset('blank'));
        this.sampleEvent.set(webhook?.events[0] ?? 'chapters.discovered');
      });
    });
  }

  protected change(patch: Partial<WebhookForm>) {
    this.form.set({ ...this.form(), ...patch });
  }

  protected choosePreset(event: Event) {
    const value = (event.target as HTMLSelectElement).value;

    this.applyPreset(WEBHOOK_PRESETS.find((preset) => preset === value) ?? 'blank');
  }

  private applyPreset(preset: WebhookPreset) {
    this.form.set(webhookPreset(preset));
    this.sampleEvent.set(this.form().events[0] ?? 'chapters.discovered');
  }

  protected toggleEvent(event: WebhookEvent) {
    const events = this.form().events;

    this.change({ events: events.includes(event) ? events.filter((value) => value !== event) : [...events, event] });
  }

  protected toggleBody(send: boolean) {
    this.change({ body: send ? (this.form().body ?? '') : null });
  }

  protected addHeader() {
    this.change({ headers: [...this.form().headers, { name: '', value: '' }] });
  }

  protected removeHeader(index: number) {
    this.change({ headers: this.form().headers.filter((_, position) => position !== index) });
  }

  protected headerName(index: number, name: string) {
    this.change({ headers: this.form().headers.map((header, position) => (position === index ? { ...header, name } : header)) });
  }

  protected headerValue(index: number, value: string) {
    this.change({ headers: this.form().headers.map((header, position) => (position === index ? { ...header, value } : header)) });
  }

  /** Asks the subpage to save the form, when it is valid. */
  submit() {
    if (this.valid()) {
      this.saved.emit(this.form());
    }
  }

  protected showPreview() {
    this.previewed.emit({ form: this.form(), event: this.sampleEvent() });
  }
}
