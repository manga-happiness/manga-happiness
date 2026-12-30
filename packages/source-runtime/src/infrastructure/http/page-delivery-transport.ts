import { SourceError } from '@manga-happiness/extractor-sdk';
import type { HttpRequest, HttpTransport } from '@manga-happiness/extractor-sdk';
import type { PageDelivery } from '../../domain/models/session/page-delivery.js';
import type { RuntimeSession } from '../../domain/models/session/runtime-session.js';
import { SolverAttemptError } from '../../domain/models/solver/solver-attempt-error.js';
import type { SolverPage } from '../../domain/models/solver/solver-page.js';
import type { SolverPageRequest } from '../../domain/models/solver/solver-page-request.js';
import type { SolverReference } from '../../domain/models/solver/solver-reference.js';
import { pageRequest } from '../../domain/services/page-requests.js';
import { isClearanceCookie } from '../../domain/services/solver-cookies.js';

type DeliverablePage = NonNullable<ReturnType<typeof pageRequest>>;

/**
 * Answers with a page a solver requested when the site challenges the server's own request and a solver delivers that
 * site's pages. The server always asks first, so a site that stops refusing it is used directly again. Only requests
 * the solver makes exactly as the source did are delivered, never an image.
 */
export class PageDeliveryTransport implements HttpTransport {
  constructor(
    private readonly delegate: HttpTransport,
    private readonly session: RuntimeSession,
    private readonly delivery: PageDelivery,
    private readonly deliver: (request: SolverPageRequest) => Promise<SolverPage>,
    private readonly report: (solver: SolverReference, delivered: boolean, durationMs: number) => void,
    private readonly now: () => number,
  ) {}

  async request(request: HttpRequest): Promise<Response> {
    const generation = this.session.generation;

    try {
      return await this.delegate.request(request);
    } catch (error) {
      if (!(error instanceof SourceError) || error.code !== 'CHALLENGE') {
        throw error;
      }

      const origin = new URL(typeof error.details.url === 'string' ? error.details.url : request.url).origin;
      const solver = this.delivery.solver(origin);
      const page = solver && pageRequest(request);

      if (!solver || !page || generation !== this.session.generation) {
        throw error;
      }

      return this.deliverFrom(origin, solver, request, page, generation, error);
    }
  }

  /** The page from [first] or, when it is not used for pages, from the next solver that opened the site. */
  private async deliverFrom(
    origin: string,
    first: SolverReference,
    request: HttpRequest,
    page: DeliverablePage,
    generation: number,
    refusal: SourceError,
  ): Promise<Response> {
    this.delivery.pending++;

    try {
      for (let solver: SolverReference | undefined = first; solver; solver = this.delivery.solver(origin)) {
        const startedAt = this.now();

        try {
          const delivered = await this.deliver({
            ...page,
            solver: solver.id,
            priority: request.priority ?? 'background',
            ...(request.signal ? { signal: request.signal } : {}),
          });
          const response = await this.respond(request, delivered, generation);

          this.report(solver, true, this.now() - startedAt);

          return response;
        } catch (failure) {
          request.signal?.throwIfAborted();

          if (failure instanceof SourceError && failure.code === 'STALE_SESSION') {
            throw failure;
          }

          // Nobody asked this solver: it left the list or does not deliver pages.
          if (failure instanceof SolverAttemptError && !failure.solver) {
            this.delivery.withdraw(origin, solver.id);
            continue;
          }

          this.report(solver, false, this.now() - startedAt);

          // Still the site's refusal, never an empty page; the recovery learns that the delivery cannot help it.
          throw new SourceError('CHALLENGE', refusal.message, { ...refusal.details, pageDelivery: 'FAILED' }, { cause: failure });
        }
      }

      // None of the solvers that opened the site delivers pages: it is the site's refusal alone.
      throw refusal;
    } finally {
      this.delivery.pending--;
    }
  }

  private async respond(request: HttpRequest, page: SolverPage, generation: number): Promise<Response> {
    if (request.redirect === 'error' && new URL(page.url).href !== new URL(request.url).href) {
      throw new SourceError('HTTP_ERROR', 'Source redirect is not allowed', { status: page.status });
    }

    if (generation !== this.session.generation) {
      throw new SourceError('STALE_SESSION', 'Session identity changed during the request');
    }

    for (const { url, cookie } of page.cookies) {
      if (!isClearanceCookie(cookie.slice(0, cookie.indexOf('=')))) {
        await this.session.mergeCookies(url, [cookie], generation);
      }
    }

    const response = new Response(page.body, { status: page.status, headers: { 'content-type': page.contentType } });

    Object.defineProperty(response, 'url', { value: page.url });

    return response;
  }
}
