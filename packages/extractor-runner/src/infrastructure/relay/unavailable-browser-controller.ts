import { SourceError } from '@manga-happiness/extractor-sdk';
import type { BrowserController, BrowserIdentityBinding, RuntimeBrowser } from '@manga-happiness/source-runtime';

/** Recovery without a backend (manual subcommands): no browser can be opened. */
export class UnavailableBrowserController implements BrowserController, BrowserIdentityBinding {
  readonly humanAvailable = false;

  async open(): Promise<RuntimeBrowser> {
    throw new SourceError('INTERVENTION_REQUIRED', 'No browser is available without the backend');
  }

  async invalidate(): Promise<void> {}
}
