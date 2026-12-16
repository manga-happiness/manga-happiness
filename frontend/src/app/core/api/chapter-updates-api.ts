import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type { ChapterStatus } from './chapter-status.models.js';
import type { ChapterUpdatePage, UpcomingReleaseCalendarPage } from './chapter-updates.models.js';
import { request } from './http-request.js';

@Injectable({ providedIn: 'root' })
export class ChapterUpdatesApi {
  private readonly http = inject(HttpClient);

  /** The forecasts predicted from [from] until before [until], both calendar days (`YYYY-MM-DD`). */
  calendar(from: string, until: string, hideNsfw: boolean, statuses: readonly ChapterStatus[], signal?: AbortSignal) {
    const params = new HttpParams({ fromObject: { from, until, hideNsfw, statuses: statuses.join(',') } });

    return request(this.http.get<UpcomingReleaseCalendarPage>('api/me/updates/calendar', { params }), signal);
  }

  page(cursor: string | null, statuses: readonly ChapterStatus[], signal?: AbortSignal) {
    const params = new HttpParams({ fromObject: { ...(cursor === null ? {} : { cursor }), statuses: statuses.join(',') } });

    return request(this.http.get<ChapterUpdatePage>('api/me/updates', { params }), signal);
  }
}
