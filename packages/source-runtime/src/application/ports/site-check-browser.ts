import type { AutomaticCheckPage, SessionCookieInput, SourceError } from '@manga-happiness/extractor-sdk';

/** An automatic browser of a challenge solver, in which a source passes a check of its site. */
export interface SiteCheckBrowser {
  /** The User-Agent it presents, which its cookies only work with. */
  readonly userAgent: string;
  readonly page: AutomaticCheckPage;
  cookies(): Promise<SessionCookieInput[]>;
  /** [listener] learns why the browser ended before `close`: its time is over or its solver lost it. */
  onLost(listener: (reason: SourceError) => void): () => void;
  close(): Promise<void>;
}
