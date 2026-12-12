import { DestroyRef, Injectable, inject, signal } from '@angular/core';
import { errorMessage } from '../../../core/api/api-errors.js';
import { WebhooksApi } from '../../../core/api/webhooks-api.js';
import type {
  RenderedRequest,
  Webhook,
  WebhookDelivery,
  WebhookEvent,
  WebhookForm,
  WebhookSummary,
} from '../../../core/api/webhooks.models.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';

/**
 * The signed-in user's webhooks for the webhooks page: the list, the webhook being edited with its
 * header values, previews, tests and the delivery history. Older responses never replace newer ones.
 */
@Injectable()
export class WebhookDirectory {
  private readonly api = inject(WebhooksApi);
  private readonly confirmation = inject(Confirmation);
  private readonly destroyRef = inject(DestroyRef);
  private readonly listState = signal<WebhookSummary[]>([]);
  private readonly loadedState = signal(false);
  private readonly editingState = signal<Webhook | null>(null);
  private readonly previewState = signal<RenderedRequest | null>(null);
  private readonly deliveriesState = signal<WebhookDelivery[]>([]);
  private readonly busyState = signal<string | null>(null);
  private readonly errorState = signal('');
  private readonly errorDetailState = signal('');
  private readonly statusState = signal('');
  private query = 0;
  /** Bumped when the editor changes webhook, so a late answer for the previous one is dropped. */
  private editQuery = 0;

  readonly webhooks = this.listState.asReadonly();
  readonly loaded = this.loadedState.asReadonly();
  /** The saved webhook open in the editor, or null for a new one. */
  readonly editing = this.editingState.asReadonly();
  readonly preview = this.previewState.asReadonly();
  readonly deliveries = this.deliveriesState.asReadonly();
  /** `load`, `save`, `preview`, `test`, `remove` or `resend` while that action runs. */
  readonly busy = this.busyState.asReadonly();
  readonly error = this.errorState.asReadonly();
  /** The header a header error is about, as the server named it. */
  readonly errorDetail = this.errorDetailState.asReadonly();
  readonly status = this.statusState.asReadonly();

  async load() {
    await this.run('load', null, async () => {
      this.listState.set(await this.api.list());
      this.loadedState.set(true);
    });
  }

  /** Opens a saved webhook in the editor, with its header values and its history. */
  async open(id: string) {
    const edit = ++this.editQuery;

    await this.run('load', null, async () => {
      const [webhook, deliveries] = await Promise.all([this.api.get(id), this.api.deliveries(id)]);

      if (edit !== this.editQuery) {
        return;
      }

      this.editingState.set(webhook);
      this.deliveriesState.set(deliveries);
      this.previewState.set(null);
    });
  }

  startNew() {
    this.editQuery++;
    this.editingState.set(null);
    this.deliveriesState.set([]);
    this.previewState.set(null);
    this.clearMessages();
  }

  /** Resolves the saved webhook, or null when saving failed. */
  async save(form: WebhookForm): Promise<Webhook | null> {
    let saved: Webhook | null = null;
    const current = this.editingState();

    await this.run('save', 'webhooks.saved', async () => {
      saved = current ? await this.api.update(current.id, form) : await this.api.create(form);
      this.editingState.set(saved);
      this.listState.set(await this.api.list());
    });

    return saved;
  }

  async previewOf(form: WebhookForm, event: WebhookEvent) {
    await this.run('preview', null, async () => this.previewState.set(await this.api.preview(form, event)));
  }

  async test(event: WebhookEvent) {
    const current = this.editingState();

    if (!current) {
      return;
    }

    await this.run('test', null, async () => {
      const delivery = await this.api.test(current.id, event);

      this.statusState.set(delivery.state === 'SENT' ? 'webhooks.testSent' : 'webhooks.testFailed');
      this.deliveriesState.set(await this.api.deliveries(current.id));
    });
  }

  async resend(delivery: WebhookDelivery) {
    const current = this.editingState();

    if (!current) {
      return;
    }

    await this.run('resend', 'webhooks.resent', async () => {
      await this.api.resend(current.id, delivery.id);
      this.deliveriesState.set(await this.api.deliveries(current.id));
    });
  }

  async refreshDeliveries() {
    const current = this.editingState();

    if (current) {
      await this.run('load', null, async () => this.deliveriesState.set(await this.api.deliveries(current.id)));
    }
  }

  async remove(webhook: WebhookSummary) {
    const accepted = await this.confirmation.ask(
      {
        header: 'webhooks.removeTitle',
        message: 'webhooks.removeMessage',
        params: { name: webhook.name },
        accept: 'webhooks.removeAccept',
        reject: 'webhooks.cancel',
        destructive: true,
      },
      this.destroyRef,
    );

    if (!accepted) {
      return;
    }

    await this.run('remove', 'webhooks.removed', async () => {
      await this.api.remove(webhook.id);

      if (this.editingState()?.id === webhook.id) {
        this.editingState.set(null);
        this.deliveriesState.set([]);
      }

      this.listState.set(await this.api.list());
    });
  }

  private clearMessages() {
    this.errorState.set('');
    this.errorDetailState.set('');
    this.statusState.set('');
  }

  private async run(kind: string, success: string | null, action: () => Promise<void>) {
    const query = ++this.query;

    this.busyState.set(kind);
    this.clearMessages();

    try {
      await action();

      if (query === this.query && success) {
        this.statusState.set(success);
      }
    } catch (error) {
      if (query === this.query) {
        this.errorState.set(errorMessage(error));
        this.errorDetailState.set(detail(error));
      }
    } finally {
      if (query === this.query) {
        this.busyState.set(null);
      }
    }
  }
}

/** The part a webhook error names (a header name), when the server sent one. */
function detail(error: unknown): string {
  const body = (error as { error?: { message?: unknown } } | null)?.error;

  return typeof body?.message === 'string' ? body.message : '';
}
