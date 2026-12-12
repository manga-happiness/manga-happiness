import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { request } from './http-request.js';
import type { RealTimeConversionRules, RealTimeConversionSave } from './real-time-conversion.models.js';

/**
 * The real-time image conversion rules and their simultaneous conversions (administrators). A
 * save with an old revision answers 409 `REAL_TIME_CONVERSION_STALE_REVISION` without changing
 * anything.
 */
@Injectable({ providedIn: 'root' })
export class RealTimeConversionApi {
  private readonly http = inject(HttpClient);
  private readonly path = 'api/settings/real-time-conversion';

  settings(signal?: AbortSignal) {
    return request(this.http.get<RealTimeConversionRules>(this.path), signal);
  }

  save(value: RealTimeConversionSave) {
    return request(this.http.put<RealTimeConversionRules>(this.path, value));
  }
}
