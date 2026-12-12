import type { BrowserObservationMessage } from '@manga-happiness/runtime-protocol';

/** Callbacks of one relayed browser. */
export interface RelayedBrowserEvents {
  observation(observer: string, observation: BrowserObservationMessage, decision?: string): void;
  closed(lost: boolean, delivery: string | null): void;
}
