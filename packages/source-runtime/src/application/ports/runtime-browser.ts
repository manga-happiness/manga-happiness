import type { BrowserPage, SessionCookieInput } from '@manga-happiness/extractor-sdk';

export interface RuntimeBrowser {
  readonly sessionId: string;
  readonly generation: number;
  readonly page: BrowserPage;
  readonly closed: boolean;
  cookies(): Promise<SessionCookieInput[]>;
  /** Whether the open page shows a challenge a person could solve: the Cloudflare interstitial or a Turnstile widget. */
  showsChallenge(): Promise<boolean>;
  syncCookies(): Promise<void>;
  onLost(listener: () => void): () => void;
  close(): Promise<void>;
}
