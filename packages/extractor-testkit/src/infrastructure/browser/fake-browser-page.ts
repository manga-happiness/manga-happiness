import { assertJson, SourceError } from '@manga-happiness/extractor-sdk';
import type { BrowserPage, JsonValue } from '@manga-happiness/extractor-sdk';
import type { FakeEvaluation } from '../../application/models/fake-evaluation.js';

const RESULT_MAX_BYTES = 1024 * 1024;

/**
 * A browser page for source tests: it records every navigation and evaluation and answers `evaluate` with
 * the programmed function, applying the host's limits. A script the function throws on fails with
 * `BROWSER_FAILED` and reason `SCRIPT_ERROR`, as on a real page, without the thrown text.
 */
export class FakeBrowserPage implements BrowserPage {
  readonly visited: string[] = [];
  readonly evaluations: { script: string; argument?: JsonValue }[] = [];

  constructor(
    private readonly options: {
      evaluate?: FakeEvaluation;
      imageUrls?: string[];
    } = {},
  ) {}

  async goto(url: string, signal?: AbortSignal): Promise<void> {
    signal?.throwIfAborted();
    this.visited.push(url);
  }

  /** Nothing loads on a fake page, so no resource is ever observed. */
  observeResources(): () => void {
    return () => {};
  }

  async imageUrls(): Promise<string[]> {
    return [...(this.options.imageUrls ?? [])];
  }

  async evaluate<T extends JsonValue>(script: string, argument?: JsonValue, signal?: AbortSignal): Promise<T> {
    signal?.throwIfAborted();
    this.evaluations.push({ script, ...(argument !== undefined ? { argument: structuredClone(argument) } : {}) });
    let value: unknown;

    try {
      value = await (this.options.evaluate ?? (() => null))(script, argument === undefined ? undefined : structuredClone(argument));
    } catch {
      throw new SourceError('BROWSER_FAILED', 'The page script failed', { reason: 'SCRIPT_ERROR' });
    }

    try {
      assertJson(value);
    } catch {
      throw new SourceError('BROWSER_FAILED', 'The page script did not return JSON', { reason: 'NOT_JSON' });
    }

    if (new TextEncoder().encode(JSON.stringify(value)).byteLength > RESULT_MAX_BYTES) {
      throw new SourceError('BROWSER_FAILED', 'The page script result is too large', { reason: 'RESULT_TOO_LARGE' });
    }

    return structuredClone(value) as T;
  }
}
