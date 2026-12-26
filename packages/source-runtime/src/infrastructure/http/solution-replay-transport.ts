import { SourceError } from '@manga-happiness/extractor-sdk';
import type { HttpRequest, HttpTransport } from '@manga-happiness/extractor-sdk';
import type { RuntimeSession } from '../../domain/models/session/runtime-session.js';

/**
 * Repeats a request the site challenged, or the session dropped, because a solver's solution replaced the identity it
 * left with: with the new one it may need no verification. A change someone configured still ends the request.
 */
export class SolutionReplayTransport implements HttpTransport {
  constructor(
    private readonly delegate: HttpTransport,
    private readonly session: RuntimeSession,
  ) {}

  async request(request: HttpRequest): Promise<Response> {
    const configured = this.session.configuredGeneration;

    for (;;) {
      const generation = this.session.generation;

      try {
        return await this.delegate.request(request);
      } catch (error) {
        const outdated = generation !== this.session.generation && configured === this.session.configuredGeneration;

        if (!outdated || !(error instanceof SourceError) || (error.code !== 'CHALLENGE' && error.code !== 'STALE_SESSION')) {
          throw error;
        }

        request.signal?.throwIfAborted();
      }
    }
  }
}
