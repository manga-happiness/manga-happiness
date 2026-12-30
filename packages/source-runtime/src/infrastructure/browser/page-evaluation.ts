import type { Page as PlaywrightPage } from 'playwright';
import { SourceError } from '@manga-happiness/extractor-sdk';
import type { JsonValue } from '@manga-happiness/extractor-sdk';
import { pageExpression, pageResult, scriptFailure } from './page-script.js';

/**
 * Evaluates [script], the text of a function expression, in the main world of [page] with [argument] and
 * answers its JSON result. The expression goes to the page as one protocol evaluation, so the site's content
 * security policy does not block it. The page serializes the result itself and refuses one too large before it
 * crosses; a failure carries only its reason, never the page's error text. An abort by timeout is `TIMEOUT`.
 */
export async function evaluateInPage<T extends JsonValue>(
  page: PlaywrightPage,
  script: string,
  argument: JsonValue | undefined,
  signal?: AbortSignal,
): Promise<T> {
  signal?.throwIfAborted();

  const expression = pageExpression(script, argument);
  let abort: (() => void) | undefined;
  const aborted = new Promise<never>((_, reject) => {
    abort = () => reject(signal!.reason);
    signal?.addEventListener('abort', abort, { once: true });
  });
  let answer: unknown;

  try {
    answer = await Promise.race([page.evaluate(expression), aborted]);
  } catch {
    if (signal?.aborted) {
      if (signal.reason instanceof DOMException && signal.reason.name === 'TimeoutError') {
        throw scriptFailure('TIMEOUT', 'The page script did not finish in time');
      }

      throw signal.reason;
    }

    if (page.isClosed()) {
      throw new SourceError('BROWSER_LOST', 'The page closed during the script');
    }

    // A script that does not even parse fails like one that throws.
    throw scriptFailure('SCRIPT_ERROR', 'The page script failed');
  } finally {
    if (abort) {
      signal?.removeEventListener('abort', abort);
    }
  }

  return pageResult<T>(answer);
}
