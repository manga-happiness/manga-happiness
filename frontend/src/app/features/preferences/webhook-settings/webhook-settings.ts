import { LucideArrowLeft, LucidePencil, LucidePlus, LucideTrash } from '@lucide/angular';
import { Component, computed, effect, inject, input, untracked, viewChild } from '@angular/core';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import type { WebhookEvent, WebhookForm } from '../../../core/api/webhooks.models.js';
import { AuthSession } from '../../../core/auth/auth-session.js';
import { LibraryCategories } from '../../../core/library/library-categories.js';
import { SaveBar } from '../../../shared/ui/save-bar/save-bar.js';
import { SettingsSection } from '../../../shared/ui/settings-section/settings-section.js';
import { WebhookDirectory } from '../data-access/webhook-directory.js';
import { WebhookEditor } from '../webhook-editor/webhook-editor.js';
import { WebhookHistory } from '../webhook-history/webhook-history.js';

/**
 * The **Webhooks** page of Preferences: the list of the user's own webhooks, with direct actions to
 * create, edit and remove, and the subpage of one webhook (`&webhook=<id>` or `&webhook=new`) with the
 * editor, preview, test, delivery history and its single "Salvar". Administrators get a link to every
 * user's webhooks in the server settings.
 */
@Component({
  selector: 'app-webhook-settings',
  imports: [
    LucideArrowLeft,
    LucidePencil,
    LucidePlus,
    LucideTrash,
    RouterLink,
    TranslatePipe,
    ButtonModule,
    SaveBar,
    SettingsSection,
    WebhookEditor,
    WebhookHistory,
  ],
  providers: [WebhookDirectory],
  templateUrl: './webhook-settings.html',
  styleUrl: './webhook-settings.scss',
})
export class WebhookSettings {
  protected readonly directory = inject(WebhookDirectory);
  protected readonly categories = inject(LibraryCategories);
  private readonly auth = inject(AuthSession);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  protected readonly editor = viewChild(WebhookEditor);
  /** The webhook of the subpage: its id, `new`, or nothing for the list. */
  readonly webhook = input<string | undefined>(undefined);
  protected readonly admin = computed(() => this.auth.hasRole('admin'));
  /** The subpage shows a saved webhook only once it loads; a new one at once. */
  protected readonly editing = computed(() => {
    const id = this.webhook();
    const open = this.directory.editing();

    return id === 'new' ? null : open?.id === id ? open : undefined;
  });

  constructor() {
    void this.directory.load();
    void this.categories.reload().catch(() => undefined);
    effect(() => {
      const id = this.webhook();

      untracked(() => {
        if (id === 'new' || id === undefined) {
          this.directory.startNew();
        } else if (this.directory.editing()?.id !== id) {
          void this.directory.open(id);
        }
      });
    });
  }

  protected open(id: string) {
    void this.router.navigate([], { relativeTo: this.route, queryParams: { page: 'webhooks', webhook: id } });
  }

  protected async save(form: WebhookForm) {
    const id = this.webhook();
    const saved = await this.directory.save(form);

    if (saved && id === 'new') {
      void this.router.navigate([], { relativeTo: this.route, queryParams: { page: 'webhooks', webhook: saved.id }, replaceUrl: true });
    }
  }

  protected submit() {
    this.editor()?.submit();
  }

  protected preview(value: { form: WebhookForm; event: WebhookEvent }) {
    void this.directory.previewOf(value.form, value.event);
  }
}
