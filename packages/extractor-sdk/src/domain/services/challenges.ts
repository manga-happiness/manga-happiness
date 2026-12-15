import { SourceError } from '../models/source/source-error.js';

const ORCHESTRATOR = /^(?:https?:\/\/[^/\s]+)?\/cdn-cgi\/challenge-platform\/(?:[^\s<>]+\/)?orchestrate\//i;
const CHALLENGE_OPTIONS = /^\s*(?:\(\s*function\s*\(\s*\)\s*\{\s*)?window\._cf_chl_opt\s*=\s*\{/;
const RAW_TEXT = new Set(['script', 'style', 'textarea', 'title', 'xmp', 'iframe', 'noembed', 'noframes', 'noscript']);

/** Whether a page's HTML is the Cloudflare interstitial itself, not an ordinary page that embeds Turnstile. */
export function isChallengeInterstitial(html: string): boolean {
  if (!/_cf_chl_opt|\/cdn-cgi\/challenge-platform\//i.test(html)) {
    return false;
  }

  // Inspect the bounded HTML prefix without matching script examples in comments, attributes or raw text.
  const tags = /<!--[\s\S]*?(?:-->|$)|<(\/?)([a-z][\w:-]*)(?=[\s/>])((?:[^'"<>]|"[^"]*"|'[^']*')*)>/gi;
  let templates = 0;

  for (let tag = tags.exec(html); tag; tag = tags.exec(html)) {
    const name = tag[2]?.toLowerCase();
    const closing = tag[1] === '/';

    if (name === 'template') {
      templates = Math.max(0, templates + (closing ? -1 : 1));
    } else if (name === 'plaintext' && !closing) {
      break;
    } else if (name && !closing && RAW_TEXT.has(name)) {
      const contentStart = tags.lastIndex;
      const end = new RegExp(`</${name}\\s*>`, 'gi');

      end.lastIndex = contentStart;
      const close = end.exec(html);

      tags.lastIndex = close ? end.lastIndex : html.length;

      if (name === 'script' && templates === 0) {
        const attributes = new Map<string, string>();

        for (const [, key, double, single, bare] of tag[3]!.matchAll(/([^\s=/>]+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+)))?/g)) {
          const attribute = key!.toLowerCase();

          if (!attributes.has(attribute)) {
            attributes.set(attribute, double ?? single ?? bare ?? '');
          }
        }

        const type = attributes.get('type')?.trim().toLowerCase();
        const src = attributes.get('src');

        if (!type || /^(?:module|(?:application|text)\/(?:java|ecma)script)$/.test(type)) {
          if (src !== undefined ? ORCHESTRATOR.test(src.trim()) : CHALLENGE_OPTIONS.test(html.slice(contentStart, close?.index))) {
            return true;
          }
        }
      }
    }
  }

  return false;
}

export async function assertNoChallengeHeader(response: Response, url: string): Promise<void> {
  if (response.headers.get('cf-mitigated')?.toLowerCase() === 'challenge') {
    await response.body?.cancel().catch(() => {});

    throw new SourceError('CHALLENGE', 'Cloudflare challenge', { url, status: response.status, challengeSignal: 'cf-mitigated' });
  }
}

/** Inspect only HTML; preserve ordinary 403s and stream bytes for the real source parser. */
export async function inspectChallenge(response: Response, url: string): Promise<Response> {
  await assertNoChallengeHeader(response, url);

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

  if (isChallengeInterstitial(text)) {
    await reader.cancel().catch(() => {});

    throw new SourceError('CHALLENGE', 'Cloudflare challenge HTML', {
      url,
      status: response.status,
      challengeSignal: 'interstitial',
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
