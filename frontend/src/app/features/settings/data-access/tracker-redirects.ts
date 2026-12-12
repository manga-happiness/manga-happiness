export type RedirectKind = 'current' | 'public';

export interface Redirect {
  url: string;
  kinds: RedirectKind[];
}

/**
 * The OAuth redirect URLs of [provider] this server knows: the one under the document [base] the
 * page is opened at (deployment prefix included) and the one under the configured [publicBase].
 * Equal addresses are listed once with both kinds.
 */
export function trackerRedirects(provider: string, base: string, publicBase: string | null): Redirect[] {
  const callback = `trackers/callback/${provider}`;
  const known: [string, RedirectKind][] = [[new URL(callback, base).href, 'current']];

  if (publicBase) {
    known.push([`${publicBase.replace(/\/+$/, '')}/${callback}`, 'public']);
  }

  const byUrl = new Map<string, RedirectKind[]>();

  for (const [url, kind] of known) {
    byUrl.set(url, [...(byUrl.get(url) ?? []), kind]);
  }

  return [...byUrl].map(([url, kinds]) => ({ url, kinds }));
}
