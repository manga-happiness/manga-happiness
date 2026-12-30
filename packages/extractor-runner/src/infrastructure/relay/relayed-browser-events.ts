import type { SourceError } from '@manga-happiness/extractor-sdk';
import type { BrowserObservationMessage } from '@manga-happiness/runtime-protocol';

/** Callbacks of one relayed browser. */
export interface RelayedBrowserEvents {
  observation(observer: string, observation: BrowserObservationMessage, decision?: string): void;
  /** [reason] says why the browser of a site check ended by itself, when the backend knows. */
  closed(lost: boolean, delivery: string | null, reason?: SourceError): void;
}
