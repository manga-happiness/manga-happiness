import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { request } from './http-request.js';
import type { LogFilter, LogPage, LogSettings } from './logs.models.js';
import { logQuery } from './logs.models.js';

/** The administrators' log buffer: filtered pages, the export address and the buffer size. */
@Injectable({ providedIn: 'root' })
export class LogsApi {
  private readonly http = inject(HttpClient);

  page(filter: LogFilter, cursors: { after?: string | null; before?: string | null; limit?: number }, signal?: AbortSignal) {
    return request(this.http.get<LogPage>(`api/logs?${logQuery(filter, cursors)}`), signal);
  }

  /** Address of the text export with [filter], after the clearing mark [after] when given. */
  exportUrl(filter: LogFilter, after?: string | null): string {
    const query = logQuery(filter, { after: after ?? null });

    return query ? `api/logs/export?${query}` : 'api/logs/export';
  }

  settings() {
    return request(this.http.get<LogSettings>('api/settings/logs'));
  }

  saveSettings(bufferMegabytes: number) {
    return request(this.http.put<LogSettings>('api/settings/logs', { bufferMegabytes }));
  }
}
