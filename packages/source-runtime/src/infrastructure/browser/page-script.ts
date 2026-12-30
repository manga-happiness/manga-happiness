import { SourceError } from '@manga-happiness/extractor-sdk';
import type { JsonValue } from '@manga-happiness/extractor-sdk';

/** Largest script and argument a page evaluates, in UTF-8 bytes. */
export const EVALUATE_INPUT_MAX_BYTES = 64 * 1024;
/** Largest result a page evaluation answers, as UTF-8 JSON. */
export const EVALUATE_RESULT_MAX_BYTES = 1024 * 1024;

const FAILURES = ['SCRIPT_ERROR', 'NOT_JSON', 'RESULT_TOO_LARGE'];
const bytes = (text: string) => new TextEncoder().encode(text).byteLength;

/** The failure of a page script: its [reason] only, never the page's error text. */
export const scriptFailure = (reason: string, message: string) => new SourceError('BROWSER_FAILED', message, { reason });

/**
 * The expression a page evaluates to call [script], the text of a function expression, with [argument]. The page
 * serializes the result itself, refuses one too large before it leaves and answers a failure by its reason.
 */
export function pageExpression(script: string, argument: JsonValue | undefined): string {
  if (!script.trim() || bytes(script) > EVALUATE_INPUT_MAX_BYTES) {
    throw new SourceError('INVALID_ARGUMENT', 'The page script is empty or too large');
  }

  const encoded = argument === undefined ? 'undefined' : JSON.stringify(argument);

  if (encoded === undefined || bytes(encoded) > EVALUATE_INPUT_MAX_BYTES) {
    throw new SourceError('INVALID_ARGUMENT', 'The page script argument is not JSON or is too large');
  }

  return `(async () => {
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
}

/** The result in what a page answered to [pageExpression]. */
export function pageResult<T extends JsonValue>(answer: unknown): T {
  const { failure, text } = (answer && typeof answer === 'object' ? answer : {}) as { failure?: unknown; text?: unknown };

  if (typeof failure === 'string' && FAILURES.includes(failure)) {
    throw scriptFailure(failure, 'The page script did not produce a usable result');
  }

  if (typeof text !== 'string') {
    throw scriptFailure('SCRIPT_ERROR', 'The page script failed');
  }

  if (bytes(text) > EVALUATE_RESULT_MAX_BYTES) {
    throw scriptFailure('RESULT_TOO_LARGE', 'The page script result is too large');
  }

  return JSON.parse(text) as T;
}
