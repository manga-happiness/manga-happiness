import { InjectionToken } from '@angular/core';
import { HTTP1_ONLINE_IMAGES } from '../../../core/api/runner.models.js';

/**
 * The protocol of the browser's own connection to the server (`h2`, `h3`, `http/1.1`, or empty
 * when the browser does not report it). Injectable so tests control it.
 */
export const NAVIGATION_PROTOCOL = new InjectionToken<() => string>('Navigation protocol', {
  providedIn: 'root',
  factory: () => () => navigationProtocol(globalThis.performance),
});

export function navigationProtocol(timing: Pick<Performance, 'getEntriesByType'> | undefined): string {
  const entry = timing?.getEntriesByType?.('navigation')[0] as PerformanceNavigationTiming | undefined;

  return entry?.nextHopProtocol ?? '';
}

/**
 * Online images transferred at the same time: the server's limit as it is over HTTP/2 or HTTP/3;
 * over HTTP/1.1, or a protocol the browser does not report, at most 4, so one browser connection
 * stays free besides the images and the event stream.
 */
export function effectiveOnlineConcurrency(configured: number | null | undefined, protocol: string): number {
  const limit = configured && configured > 0 ? configured : HTTP1_ONLINE_IMAGES;

  return protocol === 'h2' || protocol === 'h3' ? limit : Math.min(limit, HTTP1_ONLINE_IMAGES);
}
