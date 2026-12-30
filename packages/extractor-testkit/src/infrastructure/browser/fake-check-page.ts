import type { AutomaticCheckPage, JsonValue, SiteCheck } from '@manga-happiness/extractor-sdk';
import type { FakeEvaluation } from '../../application/models/fake-evaluation.js';
import { FakeBrowserPage } from './fake-browser-page.js';

/**
 * The page of an automatic browser for the checks of a site, for source tests: it records every navigation, evaluation
 * and check, answers `evaluate` as `FakeBrowserPage` does and `pass` with [options.pass], true by default.
 */
export class FakeCheckPage implements AutomaticCheckPage {
  readonly passed: SiteCheck[] = [];
  private readonly page: FakeBrowserPage;

  constructor(private readonly options: { evaluate?: FakeEvaluation; pass?: (check: SiteCheck) => boolean | Promise<boolean> } = {}) {
    this.page = new FakeBrowserPage(options.evaluate ? { evaluate: options.evaluate } : {});
  }

  get visited(): readonly string[] {
    return this.page.visited;
  }

  get evaluations(): readonly { script: string; argument?: JsonValue }[] {
    return this.page.evaluations;
  }

  goto(url: string, signal?: AbortSignal): Promise<void> {
    return this.page.goto(url, signal);
  }

  evaluate<T extends JsonValue>(script: string, argument?: JsonValue, signal?: AbortSignal): Promise<T> {
    return this.page.evaluate<T>(script, argument, signal);
  }

  async pass(check: SiteCheck, signal?: AbortSignal): Promise<boolean> {
    signal?.throwIfAborted();
    this.passed.push(check);

    return (await this.options.pass?.(check)) ?? true;
  }
}
