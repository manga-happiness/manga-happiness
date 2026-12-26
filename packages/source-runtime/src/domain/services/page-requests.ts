import type { HttpRequest } from '@manga-happiness/extractor-sdk';
import type { PageRequest } from '../models/solver/page-request.js';

/** Longest form a solver submits. */
const FORM_MAX_LENGTH = 64 * 1024;
const FORM_TYPE = 'application/x-www-form-urlencoded';
/** Headers a browser sets by itself for the same request: losing the source's values does not change what it asks. */
const BROWSER_HEADERS =
  /^(?:accept(?:-.*)?|referer|origin|sec-.*|x-requested-with|cache-control|pragma|priority|upgrade-insecure-requests)$/;

/**
 * [request] as a solver can make it, or undefined when it cannot make the same one: an image, another method, a
 * body that is not a form, or a header the solver would leave out, such as `Authorization`.
 */
export function pageRequest(request: HttpRequest): PageRequest | undefined {
  const method = (request.method ?? 'GET').toUpperCase();
  const headers = new Headers(request.headers);
  const type = headers.get('content-type')?.split(';')[0]?.trim().toLowerCase();

  headers.delete('content-type');

  if (request.destination === 'image' || [...headers.keys()].some((name) => !BROWSER_HEADERS.test(name))) {
    return undefined;
  }

  if (method === 'GET') {
    return request.body === undefined ? { url: request.url, method } : undefined;
  }

  if (method !== 'POST' || type !== FORM_TYPE || !request.body || request.body.length > FORM_MAX_LENGTH) {
    return undefined;
  }

  const form = formText(request.body);

  return form ? { url: request.url, method, form } : undefined;
}

/** The text of a form, which reaches the runner's network as bytes. */
function formText(body: string | Uint8Array): string | undefined {
  if (typeof body === 'string') {
    return body;
  }

  try {
    return new TextDecoder('utf-8', { fatal: true }).decode(body);
  } catch {
    return undefined;
  }
}
