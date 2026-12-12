import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type { TrackerConnection, TrackerTest, TrackerWork, Trackers } from './trackers.models.js';
import { request, segment } from './http-request.js';

/** The signed-in user's tracker connections; every provider call happens on the server. */
@Injectable({ providedIn: 'root' })
export class TrackersApi {
  private readonly http = inject(HttpClient);

  list(signal?: AbortSignal) {
    return request(this.http.get<Trackers>('api/me/trackers'), signal);
  }

  /** The provider page to open; [connectionId] authenticates that connection again. */
  authorize(provider: string, connectionId?: string) {
    return request(
      this.http.post<{ authorizationUrl: string }>(`api/me/trackers/${segment(provider)}/authorize`, connectionId ? { connectionId } : {}),
    );
  }

  /** Signs a password provider in; the password goes once to the server and is never kept. */
  signIn(provider: string, username: string, password: string, connectionId?: string) {
    return request(
      this.http.post<TrackerConnection>(`api/me/trackers/${segment(provider)}/sign-in`, {
        username,
        password,
        ...(connectionId ? { connectionId } : {}),
      }),
    );
  }

  /** Finishes an authorization from the page the provider returned to. */
  complete(provider: string, code: string, state: string) {
    return request(this.http.post<TrackerConnection>('api/me/trackers/oauth/complete', { provider, code, state }));
  }

  test(connectionId: string) {
    return request(this.http.post<TrackerTest>(`api/me/trackers/connections/${segment(connectionId)}/test`, {}));
  }

  disconnect(connectionId: string) {
    return request(this.http.delete<null>(`api/me/trackers/connections/${segment(connectionId)}`, { observe: 'body' }));
  }

  search(connectionId: string, query: string, signal?: AbortSignal) {
    return request(this.http.post<TrackerWork[]>(`api/me/trackers/connections/${segment(connectionId)}/search`, { query }), signal);
  }
}
