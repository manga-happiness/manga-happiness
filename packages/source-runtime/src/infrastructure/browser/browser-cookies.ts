import type { Cookie } from 'playwright';
import type { SessionCookieInput } from '@manga-happiness/extractor-sdk';

export function browserCookieInput(cookie: Omit<Cookie, 'sameSite'> & Partial<Pick<Cookie, 'sameSite'>>): SessionCookieInput {
  const host = cookie.domain.replace(/^\./, '');
  const attributes = [`${cookie.name}=${cookie.value}`, `Path=${cookie.path}`];

  if (cookie.domain.startsWith('.')) {
    attributes.push(`Domain=${cookie.domain}`);
  }

  if (cookie.secure) {
    attributes.push('Secure');
  }

  if (cookie.httpOnly) {
    attributes.push('HttpOnly');
  }

  if (cookie.sameSite) {
    attributes.push(`SameSite=${cookie.sameSite}`);
  }

  if (cookie.expires > 0) {
    attributes.push(`Expires=${new Date(cookie.expires * 1000).toUTCString()}`);
  }

  return {
    url: `${cookie.secure ? 'https' : 'http'}://${host}${cookie.path}`,
    cookie: attributes.join('; '),
  };
}
