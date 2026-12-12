import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type {
  RenderedRequest,
  Webhook,
  WebhookDelivery,
  WebhookEvent,
  WebhookForm,
  WebhookOverview,
  WebhookSummary,
} from './webhooks.models.js';
import { request, segment } from './http-request.js';

/** The signed-in user's webhooks, and the administrators' overview of every webhook. */
@Injectable({ providedIn: 'root' })
export class WebhooksApi {
  private readonly http = inject(HttpClient);

  list() {
    return request(this.http.get<WebhookSummary[]>('api/me/webhooks'));
  }

  get(id: string) {
    return request(this.http.get<Webhook>(`api/me/webhooks/${segment(id)}`));
  }

  create(form: WebhookForm) {
    return request(this.http.post<Webhook>('api/me/webhooks', form));
  }

  update(id: string, form: WebhookForm) {
    return request(this.http.put<Webhook>(`api/me/webhooks/${segment(id)}`, form));
  }

  remove(id: string) {
    return request(this.http.delete<null>(`api/me/webhooks/${segment(id)}`, { observe: 'body' }));
  }

  preview(form: WebhookForm, event: WebhookEvent) {
    return request(this.http.post<RenderedRequest>('api/me/webhooks/preview', { webhook: form, event }));
  }

  test(id: string, event: WebhookEvent) {
    return request(this.http.post<WebhookDelivery>(`api/me/webhooks/${segment(id)}/test`, { event }));
  }

  deliveries(id: string) {
    return request(this.http.get<WebhookDelivery[]>(`api/me/webhooks/${segment(id)}/deliveries`));
  }

  resend(id: string, deliveryId: string) {
    return request(this.http.post<WebhookDelivery>(`api/me/webhooks/${segment(id)}/deliveries/${segment(deliveryId)}/resend`, {}));
  }

  overview() {
    return request(this.http.get<WebhookOverview[]>('api/admin/webhooks'));
  }
}
