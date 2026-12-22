import type { Page as PlaywrightPage } from 'playwright';
import { SourceError } from '@manga-happiness/extractor-sdk';
import type { JsonValue } from '@manga-happiness/extractor-sdk';

/** Largest script and argument a page evaluates, in UTF-8 bytes. */
export const EVALUATE_INPUT_MAX_BYTES = 64 * 1024;
/** Largest result a page evaluation answers, as UTF-8 JSON. */
export const EVALUATE_RESULT_MAX_BYTES = 1024 * 1024;

type PageAnswer = { text: string } | { failure: 'SCRIPT_ERROR' | 'NOT_JSON' | 'RESULT_TOO_LARGE' };

const bytes = (text: string) => new TextEncoder().encode(text).byteLength;
const failed = (reason: string, message: string) => new SourceError('BROWSER_FAILED', message, { reason });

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

  if (!script.trim() || bytes(script) > EVALUATE_INPUT_MAX_BYTES) {
    throw new SourceError('INVALID_ARGUMENT', 'The page script is empty or too large');
  }

  const encoded = argument === undefined ? 'undefined' : JSON.stringify(argument);

  if (encoded === undefined || bytes(encoded) > EVALUATE_INPUT_MAX_BYTES) {
    throw new SourceError('INVALID_ARGUMENT', 'The page script argument is not JSON or is too large');
  }

  const expression = `(async () => {
  let value;
  try {
    const run = (${script}\n);
    value = await run(${encoded});
  } catch {
    return { failure: 'SCRIPT_ERROR' };
  }
  let text;
  try {
    text = JSON.stringify(value);
  } catch {
    return { failure: 'NOT_JSON' };
  }
  if (typeof text !== 'string') {
    return { failure: 'NOT_JSON' };
  }
  return text.length > ${EVALUATE_RESULT_MAX_BYTES} ? { failure: 'RESULT_TOO_LARGE' } : { text };
})()`;
  let abort: (() => void) | undefined;
  const aborted = new Promise<never>((_, reject) => {
    abort = () => reject(signal!.reason);
    signal?.addEventListener('abort', abort, { once: true });
  });
  let answer: PageAnswer;

  try {
    answer = await Promise.race([page.evaluate(expression) as Promise<PageAnswer>, aborted]);
  } catch {
    if (signal?.aborted) {
      if (signal.reason instanceof DOMException && signal.reason.name === 'TimeoutError') {
        throw failed('TIMEOUT', 'The page script did not finish in time');
      }

      throw signal.reason;
    }

    if (page.isClosed()) {
      throw new SourceError('BROWSER_LOST', 'The page closed during the script');
    }

    // A script that does not even parse fails like one that throws.
    throw failed('SCRIPT_ERROR', 'The page script failed');
  } finally {
    if (abort) {
      signal?.removeEventListener('abort', abort);
    }
  }

  if ('failure' in answer) {
    throw failed(answer.failure, 'The page script did not produce a usable result');
  }

  if (bytes(answer.text) > EVALUATE_RESULT_MAX_BYTES) {
    throw failed('RESULT_TOO_LARGE', 'The page script result is too large');
  }

  return JSON.parse(answer.text) as T;
}
