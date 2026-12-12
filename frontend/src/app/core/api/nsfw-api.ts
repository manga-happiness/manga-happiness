import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type { WorkNsfw } from './catalog.models.js';
import { request, segment } from './http-request.js';

/** Whether the user's lists start hiding NSFW works, and whether the user's OPDS feeds hide them. */
export interface NsfwPreferences {
  hideNsfw: boolean;
  hideNsfwOpds: boolean;
}

/** NSFW classification of works, the server propagation setting and each user's list and OPDS preferences. */
@Injectable({ providedIn: 'root' })
export class NsfwApi {
  private readonly http = inject(HttpClient);

  preference() {
    return request(this.http.get<NsfwPreferences>('api/me/nsfw-preference'));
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
