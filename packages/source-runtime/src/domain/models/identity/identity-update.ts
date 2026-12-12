import type { SessionCookieInput, SessionIdentity } from '@manga-happiness/extractor-sdk';

export interface IdentityUpdate {
  expectedGeneration: number;
  userAgent?: string;
  proxy?: string | null;
  policy?: SessionIdentity['policy'];
  cookies?: SessionCookieInput[];
  replaceCookies?: boolean;
}
