import { getDomain } from 'tldts';
import type { FetchDestination } from '../../domain/models/http/fetch-destination.js';

/** `Sec-Fetch-Site` values, nearest first; a redirect chain keeps the farthest it reached. */
const SITES = ['none', 'same-origin', 'same-site', 'cross-site'] as const;

type FetchSite = (typeof SITES)[number];

const MODES: Record<FetchDestination, string> = { document: 'navigate', empty: 'cors', image: 'no-cors' };

/** Chrome's `Accept` for each destination; a fetch keeps `*` (or what the source set). */
const ACCEPTS: Partial<Record<FetchDestination, string>> = {
  document:
    'text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8,application/signed-exchange;v=b3;q=0.7',
  image: 'image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8',
};

/** The registrable domain of a host (eTLD+1 by the public suffix list, private suffixes included), or the host itself. */
function site(url: URL): string {
  return getDomain(url.hostname, { allowPrivateDomains: true }) ?? url.hostname;
}

/** `Sec-Fetch-Site` between the page that makes a request and its target, schemeful as browsers compare sites. */
export function fetchSite(initiator: URL, target: URL): Exclude<FetchSite, 'none'> {
  if (initiator.origin === target.origin) {
    return 'same-origin';
  }

  return initiator.protocol === target.protocol && site(initiator) === site(target) ? 'same-site' : 'cross-site';
}

/** The `Referer` a browser sends for [referrer] under its default policy, `strict-origin-when-cross-origin`. */
export function browserReferrer(referrer: string, target: URL): string | undefined {
  let source: URL;

  try {
    source = new URL(referrer);
  } catch {
    return referrer;
  }

  if (source.protocol === 'https:' && target.protocol !== 'https:') {
    return undefined;
  }

  source.hash = '';

  return source.origin === target.origin ? source.href : `${source.origin}/`;
}

/**
 * Sets on [headers] the fetch metadata a browser sends for one hop of a request to [target]: what it is for, how far
 * the target is from [initiator] (never nearer than [previous], the farthest an earlier hop reached) and the source's
 * [referrer] under the browser's default policy. Answers the `Sec-Fetch-Site` sent.
 */
export function applyFetchMetadata(
  headers: Headers,
  destination: FetchDestination,
  target: URL,
  initiator: URL | undefined,
  referrer: string | null,
  previous?: FetchSite,
): FetchSite {
  const reached: FetchSite = initiator ? fetchSite(initiator, target) : 'none';
  // A navigation the user started stays `none` through its redirects; anything else keeps the farthest site reached.
  const value: FetchSite =
    previous === undefined ? reached : previous === 'none' ? 'none' : SITES[Math.max(SITES.indexOf(previous), SITES.indexOf(reached))]!;

  headers.set('sec-fetch-site', value);
  headers.set('sec-fetch-mode', MODES[destination]);
  headers.set('sec-fetch-dest', destination);

  if (destination === 'document') {
    headers.set('sec-fetch-user', '?1');
    headers.set('upgrade-insecure-requests', '1');
  } else {
    headers.delete('sec-fetch-user');
    headers.delete('upgrade-insecure-requests');
  }

  const accept = ACCEPTS[destination];

  if (accept && !headers.has('accept')) {
    headers.set('accept', accept);
  }

  const sent = referrer ? browserReferrer(referrer, target) : undefined;

  if (sent) {
    headers.set('referer', sent);
  } else {
    headers.delete('referer');
  }

  return value;
}
