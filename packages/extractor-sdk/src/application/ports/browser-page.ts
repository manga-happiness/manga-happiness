import type { BrowserObservation } from '../../domain/models/browser/browser-observation.js';
import type { BrowserResponseFilter } from '../../domain/models/browser/browser-response-filter.js';
import type { BrowserResponseObservation } from '../../domain/models/browser/browser-response-observation.js';

export interface BrowserPage {
  goto(url: string, signal?: AbortSignal): Promise<void>;
  observeResources(listener: (resource: BrowserObservation) => boolean | void): () => void;
  imageUrls(): Promise<string[]>;
  observeResponses?(filter: BrowserResponseFilter, listener: (response: BrowserResponseObservation) => void): () => void;
}
