import { SourceError } from '../models/source/source-error.js';

/**
 * Markers of the Cloudflare interstitial itself. Ordinary pages may embed Turnstile or prefetch
 * challenges.cloudflare.com and load the challenge-platform/scripts/jsd beacon, so neither counts.
 */
const INTERSTITIAL = /cf-chl-|_cf_chl_opt|challenge-platform\/(?!scripts\/jsd\/)|<title>\s*Just a moment/i;

/** Whether a page's HTML is the Cloudflare interstitial itself, not an ordinary page that embeds Turnstile. */
export function isChallengeInterstitial(html: string): boolean {
  return INTERSTITIAL.test(html);
}

/** Inspect only HTML; preserve ordinary 403s and stream bytes for the real source parser. */
export async function inspectChallenge(response: Response, url: string): Promise<Response> {
  if (response.headers.get('cf-mitigated')?.toLowerCase() === 'challenge') {
    await response.body?.cancel();

    throw new SourceError('CHALLENGE', 'Cloudflare challenge', { url, status: response.status });
  }

  if (!response.body || !/text\/html|application\/xhtml\+xml/i.test(response.headers.get('content-type') ?? '')) {
    return response;
  }

  const reader = response.body.getReader();
  const pending: Uint8Array[] = [];
  let size = 0;
  let ended = false;

  while (size < 8192) {
    const item = await reader.read();

    if (item.done) {
      ended = true;
      break;
    }

    pending.push(item.value);
    size += item.value.byteLength;
  }

  const prefix = new Uint8Array(Math.min(size, 8192));
  let at = 0;

  for (const chunk of pending) {
    const part = chunk.subarray(0, prefix.length - at);

    prefix.set(part, at);
    at += part.length;

    if (at === prefix.length) {
      break;
    }
  }

  const text = new TextDecoder().decode(prefix);

  if (INTERSTITIAL.test(text)) {
    await reader.cancel();

    throw new SourceError('CHALLENGE', 'Cloudflare challenge HTML', {
      url,
      status: response.status,
    });
  }

  const body = new ReadableStream<Uint8Array>(
    {
      async pull(control) {
        const first = pending.shift();

        if (first) {
          control.enqueue(first);

          return;
        }

        if (ended) {
          control.close();

          return;
        }

        try {
          const item = await reader.read();

          if (item.done) {
            control.close();
          } else {
            control.enqueue(item.value);
          }
        } catch (error) {
          control.error(error);
        }
      },
      cancel: (reason) => reader.cancel(reason),
    },
    { highWaterMark: 0 },
  );
  const result = new Response(body, {
    status: response.status,
    statusText: response.statusText,
    headers: response.headers,
  });

  Object.defineProperty(result, 'url', { value: response.url || url });

  return result;
}
