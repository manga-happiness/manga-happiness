import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type { TrackerClient, TrackerClients, TrackerTest } from './trackers.models.js';
import { request, segment } from './http-request.js';

/** OAuth clients of the tracking services, administrators only; secrets are write-only. */
@Injectable({ providedIn: 'root' })
export class TrackerClientsApi {
  private readonly http = inject(HttpClient);

  list() {
    return request(this.http.get<TrackerClients>('api/settings/trackers'));
  }

  /** A null [clientSecret] with [keepSecret] keeps the saved secret; otherwise it is replaced or cleared. */
  save(provider: string, clientId: string, clientSecret: string | null, keepSecret: boolean) {
    return request(this.http.put<TrackerClient>(`api/settings/trackers/${segment(provider)}`, { clientId, clientSecret, keepSecret }));
  }

  remove(provider: string) {
    return request(this.http.delete<null>(`api/settings/trackers/${segment(provider)}`));
  }

  /** Tests the typed values without saving them; an empty secret uses the saved one. */
  test(provider: string, clientId: string, clientSecret: string | null) {
    return request(this.http.post<TrackerTest>(`api/settings/trackers/${segment(provider)}/test`, { clientId, clientSecret }));
  }
}
