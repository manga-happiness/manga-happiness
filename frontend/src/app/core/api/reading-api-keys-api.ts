import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type { CreatedReadingApiKey, OpdsAutomationChoice, ReadingApiKey, ReadingApiKeyScope } from './reading-api-keys.models.js';
import { request, segment } from './http-request.js';

/** The signed-in user's own reading API keys, managed with the session. */
@Injectable({ providedIn: 'root' })
export class ReadingApiKeysApi {
  private readonly http = inject(HttpClient);

  list() {
    return request(this.http.get<ReadingApiKey[]>('api/me/reading-api-keys'));
  }

  create(name: string, scopes: ReadingApiKeyScope[]) {
    return request(this.http.post<CreatedReadingApiKey>('api/me/reading-api-keys', { name, scopes }));
  }

  /** The OPDS automations the caller may choose. */
  opdsChoices() {
    return request(this.http.get<{ automations: OpdsAutomationChoice[] }>('api/me/reading-api-keys/opds-choices'));
  }

  /** Whether the server serves the OPDS catalog ("Permitir OPDS"). */
  opdsStatus() {
    return request(this.http.get<{ opdsAllowed: boolean }>('api/me/opds-status'));
  }

  revoke(id: string) {
    return request(this.http.delete<null>(`api/me/reading-api-keys/${segment(id)}`, { observe: 'body' }));
  }
}
