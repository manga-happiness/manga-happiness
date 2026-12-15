import type { ImageResolver } from '../ports/image-resolver.js';
import type { SourceContext } from '../ports/source-context.js';
import type { Page } from '../../domain/models/catalog/page.js';
import type { OperationOptions } from '../../domain/models/source/operation-options.js';
import type { ImageResponse } from '../../domain/models/http/image-response.js';
import { SourceError } from '../../domain/models/source/source-error.js';
import { assertNoChallengeHeader, isChallengeInterstitial } from '../../domain/services/challenges.js';
import type { ImageRelay } from '../models/image-relay.js';

/** Resolve just before acquisition, preserving source headers and shared session transport. */
export async function fetchImage(
  context: SourceContext,
  page: Page,
  options: OperationOptions = {},
  resolve: ImageResolver = async (reference) => ({ url: reference.imageUrl ?? reference.url }),
): Promise<ImageResponse> {
  options.signal?.throwIfAborted();
  const resolved = await resolve(page, options);
  // The chapter page shows the image, as in a browser.
  const response = await context.http.request({
    destination: 'image',
    initiator: page.url,
    ...resolved,
    ...(options.signal ? { signal: options.signal } : {}),
  });

  return readImageResponse(response, resolved.url);
}

const relays = new WeakMap<ImageResponse, ImageRelay & { isUntouched(): boolean }>();

/**
 * The response an image returned by [readImageResponse] still mirrors byte for byte, so a host can
 * stream that response directly. Undefined once anyone read or cancelled the image body.
 */
export function imageRelay(image: ImageResponse): ImageRelay | undefined {
  const relay = relays.get(image);

  if (!relay?.isUntouched()) {
    return undefined;
  }

  relays.delete(image);

  return { response: relay.response, prefix: [...relay.prefix], ended: relay.ended };
}

/** Validate an already acquired SDK response without reissuing a one-use reader request. */
export async function readImageResponse(response: Response, url = response.url): Promise<ImageResponse> {
  await assertNoChallengeHeader(response, url);

  if (!response.ok || !response.body) {
    await response.body?.cancel();

    throw new SourceError('HTTP_ERROR', 'Image acquisition failed', {
      status: response.status,
      url,
    });
  }

  const reader = response.body.getReader();
  const pending: Uint8Array[] = [];
  let size = 0;
  let ended = false;

  const readPrefix = async (minimum: number): Promise<string> => {
    while (size < minimum && !ended) {
      const chunk = await reader.read();

      if (chunk.done) {
        ended = true;
        break;
      }

      pending.push(chunk.value);
      size += chunk.value.byteLength;
    }

    const prefix = new Uint8Array(Math.min(size, 8192));
    let offset = 0;

    for (const chunk of pending) {
      const part = chunk.subarray(0, prefix.byteLength - offset);

      prefix.set(part, offset);
      offset += part.byteLength;

      if (offset === prefix.byteLength) {
        break;
      }
    }

    return new TextDecoder().decode(prefix).trimStart();
  };

  try {
    const text = await readPrefix(32);
    const contentType = (response.headers.get('content-type') ?? '').split(';')[0]!.trim().toLowerCase();
    const markup = text.startsWith('<') && contentType !== 'image/svg+xml';
    const html = /<(?:!doctype\s+html|html|head|body)(?:\s|>)/i.test(text);

    if ((markup || html) && (isChallengeInterstitial(text) || isChallengeInterstitial(await readPrefix(8192)))) {
      throw new SourceError('CHALLENGE', 'Cloudflare challenge HTML', { url, status: response.status, challengeSignal: 'interstitial' });
    }

    if (!size || markup || html || !contentType.startsWith('image/')) {
      throw new SourceError('INVALID_IMAGE', 'Source did not return a binary image', { contentType, url });
    }

    let finished = false;
    let controller: ReadableStreamDefaultController<Uint8Array>;
    const body = new ReadableStream<Uint8Array>(
      {
        start: (value) => {
          controller = value;
        },
        pull: async (control) => {
          if (finished) {
            return;
          }

          const first = pending.shift();

          if (first) {
            control.enqueue(first);

            return;
          }

          if (ended) {
            finished = true;
            control.close();

            return;
          }

          try {
            const next = await reader.read();

            if (finished) {
              return;
            }

            if (next.done) {
              finished = true;
              control.close();
            } else {
              control.enqueue(next.value);
            }
          } catch (error) {
            if (!finished) {
              finished = true;
              control.error(error);
            }
          }
        },
        cancel: async (reason) => {
          finished = true;
          await reader.cancel(reason);
        },
      },
      { highWaterMark: 0 },
    );
    const image: ImageResponse = {
      body,
      contentType,
      url: response.url || url,
      cancel: async (reason) => {
        if (finished) {
          return;
        }

        finished = true;
        controller.error(reason ?? new DOMException('Image acquisition cancelled', 'AbortError'));
        await reader.cancel(reason);
      },
    };
    const length = Number(response.headers.get('content-length'));

    if (
      response.headers.has('content-length') &&
      !response.headers.has('content-encoding') &&
      Number.isSafeInteger(length) &&
      length >= 0
    ) {
      image.contentLength = length;
    }

    relays.set(image, { response, prefix: pending, ended, isUntouched: () => !finished && !body.locked });

    return image;
  } catch (error) {
    await reader.cancel(error).catch(() => {});

    throw error;
  }
}
