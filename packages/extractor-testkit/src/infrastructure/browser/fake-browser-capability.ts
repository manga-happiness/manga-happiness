import { assertJson, SourceError, UnsupportedCapabilityError } from '@manga-happiness/extractor-sdk';
import type { BrowserCapability, BrowserPage, BrowserTask, JsonValue } from '@manga-happiness/extractor-sdk';
import { FakeBrowserPage } from './fake-browser-page.js';

/**
 * Automatic browser tasks for source tests. Each `run` gets the page [options.page] makes (a new
 * `FakeBrowserPage` by default), ends with `BROWSER_FAILED` and reason `TIMEOUT` past the task's
 * `timeoutMs`, and fails with [options.failure] when it returns an error, as a host without a solver
 * or Chromium would. Browser verifications are not offered.
 */
export class FakeBrowserCapability implements BrowserCapability {
  readonly tasks: BrowserTask[] = [];

  constructor(
    private readonly options: {
      page?: () => BrowserPage;
      failure?: (task: BrowserTask) => SourceError | undefined;
    } = {},
  ) {}

  async resolve<T extends JsonValue>(): Promise<T> {
    throw new UnsupportedCapabilityError('browserVerification');
  }

  async run<T extends JsonValue>(task: BrowserTask<T>): Promise<T> {
    task.signal?.throwIfAborted();
    this.tasks.push(task as unknown as BrowserTask);
    const failure = this.options.failure?.(task as unknown as BrowserTask);

    if (failure) {
      throw failure;
    }

    const page = this.options.page?.() ?? new FakeBrowserPage();
    const deadline = new AbortController();
    const signal = task.signal ? AbortSignal.any([task.signal, deadline.signal]) : deadline.signal;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const expired = new Promise<never>((_, reject) => {
      timer = setTimeout(() => {
        deadline.abort();
        reject(new SourceError('BROWSER_FAILED', 'The browser task did not finish in time', { reason: 'TIMEOUT' }));
      }, task.timeoutMs);
    });

    try {
      const result = await Promise.race([task.run(page, signal), expired]);

      assertJson(result);

      return structuredClone(result);
    } finally {
      clearTimeout(timer);
    }
  }
}
