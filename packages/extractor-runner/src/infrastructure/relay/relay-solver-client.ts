import { LEVEL_1_4 } from '@manga-happiness/runtime-protocol';
import type {
  RuntimeSession,
  SolverClient,
  SolverIdentityResult,
  SolverPage,
  SolverPageRequest,
  SolverRequest,
} from '@manga-happiness/source-runtime';
import type { BackendRelay } from './backend-relay.js';
import { prepareSolverIdentity } from './proxy-identity.js';
import type { DeliveryFiles } from '../deliveries/delivery-files.js';

/**
 * Automatic challenge resolution, and pages of a solver, through the backend's solver queue. The backend owns the
 * list of solvers and picks the next one. The session cookies go to the solver, and its cookies and pages come back,
 * only as one-use delivery files.
 */
export class RelaySolverClient implements SolverClient {
  constructor(
    private readonly relay: BackendRelay,
    private readonly deliveries: DeliveryFiles,
    private readonly now: () => number = Date.now,
  ) {}

  async solve(session: RuntimeSession, request: SolverRequest): Promise<SolverIdentityResult> {
    const generation = session.generation;
    const identity = session.identity;
    const seed = await this.seed(session, request.url);
    const remaining = request.remainingMs?.();
    const granted = await this.relay
      .needSolver(
        {
          sourceId: session.scope.sourceId,
          sessionId: session.id,
          sessionGeneration: generation,
          interventionId: request.interventionId,
          url: request.url,
          identity: prepareSolverIdentity(identity),
          wait: request.priority?.() ?? 'interactive',
          ...(remaining !== undefined ? { deadline: this.now() + Math.max(0, remaining) } : {}),
          seed,
          ...(this.relay.supports(LEVEL_1_4) ? { exclude: [...(request.exclude ?? [])] } : {}),
        },
        request.signal,
      )
      .finally(() => this.deliveries.discard(seed).catch(() => {}));

    return {
      generation,
      userAgent: granted.userAgent,
      ...(identity.proxy ? { proxy: identity.proxy } : {}),
      networkKey: session.scope.networkKey,
      cookies: await this.deliveries.take(granted.delivery),
      ...(granted.challenge !== undefined ? { challenge: granted.challenge } : {}),
      ...(granted.solver ? { solver: granted.solver } : {}),
    };
  }

  async deliver(session: RuntimeSession, request: SolverPageRequest): Promise<SolverPage> {
    const { solver, priority, signal, ...page } = request;
    const seed = await this.seed(session, page.url);
    const ready = await this.relay
      .needPage(
        {
          sourceId: session.scope.sourceId,
          sessionId: session.id,
          sessionGeneration: session.generation,
          identity: prepareSolverIdentity(session.identity),
          solver,
          wait: priority,
          seed,
        },
        page,
        signal,
      )
      .finally(() => this.deliveries.discard(seed).catch(() => {}));

    return { ...(await this.deliveries.takePage(ready.page)), cookies: await this.deliveries.take(ready.delivery) };
  }

  private seed(session: RuntimeSession, url: string): Promise<string> {
    return this.deliveries.write(session.jar.getCookiesSync(url).map((cookie) => ({ url, cookie: cookie.toString() })));
  }
}
