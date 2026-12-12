import type { JsonValue } from '../json/json-value.js';

/** Private JSON metadata only; never image bytes, browser credentials or cookie headers. */
export interface BrowserResponseObservation {
  url: string;
  requestUrl: string;
  requestMethod: string;
  requestJson?: JsonValue;
  status: number;
  json?: JsonValue;
  error?: 'BODY_TOO_LARGE' | 'INVALID_JSON' | 'NOT_JSON' | 'UNAVAILABLE' | 'RESPONSE_LIMIT';
}
