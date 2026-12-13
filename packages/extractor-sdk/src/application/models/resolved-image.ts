import type { FetchDestination } from '../../domain/models/http/fetch-destination.js';

export interface ResolvedImage {
  url: string;
  headers?: Record<string, string>;
  redirect?: 'follow' | 'error';
  /** `image` unless the resolver says otherwise; see `HttpRequest.destination`. */
  destination?: FetchDestination;
  /** The page that shows the image unless the resolver says otherwise; see `HttpRequest.initiator`. */
  initiator?: string;
}
