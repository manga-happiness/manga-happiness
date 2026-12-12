import { SourceError } from '@manga-happiness/extractor-sdk';
import type { SessionCookieInput } from '@manga-happiness/extractor-sdk';
import type { SolverCookie } from '../models/solver/solver-cookie.js';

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
