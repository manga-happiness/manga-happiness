import { SourceError } from '@manga-happiness/extractor-sdk';
import type { SessionCookieInput } from '@manga-happiness/extractor-sdk';
import type { UserAgentOrigin } from '../models/session/user-agent-origin.js';
import type { SolverCookie } from '../models/solver/solver-cookie.js';

/**
 * Whether Cloudflare issued the cookie to the browser that passed its verification. Such a cookie works only with the
 * User-Agent and address that obtained it, so it never moves to another identity.
 */
export function isClearanceCookie(name: string): boolean {
  return name === 'cf_clearance' || name === '__cf_bm' || name.startsWith('cf_chl_');
}

/** Whether a browser of [session] starts with the cookie [name]: none that only works with a solver's User-Agent. */
export function sharedWithBrowser(session: { readonly userAgentOrigin: UserAgentOrigin }, name: string): boolean {
  return session.userAgentOrigin !== 'SOLVER' || !isClearanceCookie(name);
}

export function solverCookieInput(cookie: SolverCookie, target: string): SessionCookieInput {
  if (!cookie.name || /[\r\n;=\s]/.test(cookie.name) || /[\r\n;]/.test(cookie.value)) {
    throw new SourceError('INVALID_RESPONSE', 'Solver returned an invalid cookie');
  }

  const url = new URL(target);
  const attributes = [`${cookie.name}=${cookie.value}`, `Path=${cookie.path ?? '/'}`];

  if (cookie.domain) {
    attributes.push(`Domain=${cookie.domain}`);
  }

  if (cookie.secure) {
    attributes.push('Secure');
  }

  if (cookie.httpOnly) {
    attributes.push('HttpOnly');
  }

  if (cookie.expires && cookie.expires > 0) {
    attributes.push(`Expires=${new Date(cookie.expires * 1000).toUTCString()}`);
  }

  return { url: url.href, cookie: attributes.join('; ') };
}
