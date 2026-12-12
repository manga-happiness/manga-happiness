import type { BrowserPage, SessionCookieInput } from '@manga-happiness/extractor-sdk';

export interface RuntimeBrowser {
  readonly sessionId: string;
  readonly generation: number;
  readonly page: BrowserPage;
  readonly closed: boolean;
  cookies(): Promise<SessionCookieInput[]>;
  syncCookies(): Promise<void>;
  onLost(listener: () => void): () => void;
  close(): Promise<void>;
}
