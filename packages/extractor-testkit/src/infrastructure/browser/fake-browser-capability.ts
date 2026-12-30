import { assertJson, SourceError, UnsupportedCapabilityError } from '@manga-happiness/extractor-sdk';
import type {
  AutomaticCheckPage,
  BrowserCapability,
  BrowserPage,
  BrowserRequest,
  BrowserTask,
  JsonValue,
} from '@manga-happiness/extractor-sdk';
import { FakeBrowserPage } from './fake-browser-page.js';

/**
 * Automatic browser tasks for source tests. Each `run` gets the page [options.page] makes (a new
 * `FakeBrowserPage` by default), ends with `BROWSER_FAILED` and reason `TIMEOUT` past the task's
 * `timeoutMs`, and fails with [options.failure] when it returns an error, as a host without a solver
 * or Chromium would.
 *
 * A verification with an automatic way is collected on the page [options.checkPage] makes, as a host with a solver for
 * the checks of a site does: its errors reach the source, and a result `validate` refuses fails with
 * `INVALID_RESPONSE`. Without that page, or for a verification only a person can do, none is offered.
 */
export class FakeBrowserCapability implements BrowserCapability {
  readonly tasks: BrowserTask[] = [];
  readonly verifications: BrowserRequest[] = [];

  constructor(
    private readonly options: {
      page?: () => BrowserPage;
      checkPage?: () => AutomaticCheckPage;
      failure?: (task: BrowserTask) => SourceError | undefined;
    } = {},
  ) {}

  async resolve<T extends JsonValue>(request: BrowserRequest<T>): Promise<T> {
    const { automatic } = request;

    if (!this.options.checkPage || !automatic) {
      throw new UnsupportedCapabilityError('browserVerification');
    }

    const signal = request.signal ?? new AbortController().signal;

    signal.throwIfAborted();
    this.verifications.push(request as unknown as BrowserRequest);
    const page = this.options.checkPage();
    const result = await automatic.collect(
      {
        goto: (url, inner) => page.goto(url, inner),
        evaluate: (script, argument, inner) => page.evaluate(script, argument, inner),
        pass: async (check, inner) => {
          if (!automatic.checks.includes(check)) {
            throw new SourceError('INVALID_ARGUMENT', 'The source did not declare this check of the site');
          }

          return page.pass(check, inner);
        },
      },
      signal,
    );

    assertJson(result);

    if (!(await request.validate(result))) {
      throw new SourceError('INVALID_RESPONSE', 'Source browser data did not satisfy its validation criterion');
    }

    return structuredClone(result);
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
