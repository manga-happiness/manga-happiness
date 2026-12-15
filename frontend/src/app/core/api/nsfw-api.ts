import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type { WorkNsfw } from './catalog.models.js';
import { request, segment } from './http-request.js';

/** NSFW classification, server propagation and the account's OPDS preference. */
@Injectable({ providedIn: 'root' })
export class NsfwApi {
  private readonly http = inject(HttpClient);

  opdsPreference() {
    return request(this.http.get<{ hideNsfwOpds: boolean }>('api/me/nsfw-preference'));
  }

  /** Changes a library work's classification; a work whose classification is no longer [expected] answers 409. */
  classify(libraryId: string, expected: WorkNsfw, value: WorkNsfw) {
    return request(
      this.http.put<{ value: WorkNsfw; nsfw: boolean }>(`api/library/entries/${segment(libraryId)}/nsfw`, { value, expected }),
    );
  }

  settings() {
    return request(this.http.get<{ propagateSourceNsfw: boolean }>('api/settings/work-nsfw'));
  }

  saveSettings(propagateSourceNsfw: boolean) {
    return request(this.http.put<{ propagateSourceNsfw: boolean }>('api/settings/work-nsfw', { propagateSourceNsfw }));
  }

  /** Classifies every current library work as No; resolves how many changed. */
  disableAll() {
    return request(this.http.post<{ changed: number }>('api/settings/work-nsfw/disable-all', {}));
  }
}
