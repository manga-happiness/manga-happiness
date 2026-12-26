import type { InterventionSnapshot, RunnerRequest, SessionSnapshot } from '@manga-happiness/runtime-protocol';
import { RunnerError } from '../../domain/models/runtime/runner-error.js';
import { isSettledInterventionState } from '../../domain/services/operations.js';
import type { SourceBinding } from '../models/source-binding.js';
import type { RuntimeEventPublisher } from '../ports/runtime-event-publisher.js';

/** Public projections of source sessions and their interventions, and the session controls. */
export class SessionService {
  private bindings = new Map<string, SourceBinding>();
  private sessions = new Map<string, SessionSnapshot>();
  private interventions = new Map<string, InterventionSnapshot>();
  private bindingSubscriptions = new Map<string, () => void>();
  private cookieRevisions = new Map<string, number>();

  constructor(
    private readonly events: RuntimeEventPublisher,
    /** Lets the operations waiting for an intervention follow its state. */
    private readonly onIntervention: (snapshot: InterventionSnapshot) => void,
    private readonly now: () => number,
    private readonly retention: number,
    /** Whether the agreed level tells where the User-Agent and the pages of a session come from (since 1.4). */
    private readonly solverDetails: boolean,
  ) {}

  track(binding: SourceBinding): void {
    const id = binding.context.session.id;

    if (this.bindings.get(id) === binding) {
      return;
    }

    this.bindingSubscriptions.get(id)?.();
    this.bindings.set(id, binding);
    this.bindingSubscriptions.set(
      id,
      binding.context.controls.subscribe((snapshot) => this.intervention(snapshot)),
    );

    for (const snapshot of binding.context.controls.snapshot()) {
      this.intervention(snapshot);
    }

    this.refresh();
  }

  forget(binding: SourceBinding): void {
    const id = binding.context.session.id;

    if (this.bindings.get(id) !== binding) {
      return;
    }

    this.bindingSubscriptions.get(id)?.();
    this.bindingSubscriptions.delete(id);
    this.bindings.delete(id);
    this.sessions.delete(id);
    this.cookieRevisions.delete(id);

    for (const [key, intervention] of this.interventions) {
      if (intervention.sessionId === id) {
        this.interventions.delete(key);
      }
    }
  }

  /** Publishes a new session revision when its generation, status or cookies changed. */
  refresh(): void {
    for (const [id, binding] of this.bindings) {
      const current = binding.context.session.publicSnapshot();
      const prior = this.sessions.get(id);
      const pageDelivery = binding.context.controls.pageDelivery?.();
      const value: SessionSnapshot = {
        id,
        sourceId: current.scope.sourceId,
        sourceRevision: binding.revision,
        generation: current.generation,
        revision: prior?.revision ?? 0,
        status: current.status,
        ownUserAgent: current.ownUserAgent,
        ...(this.solverDetails ? { userAgentOrigin: current.userAgentOrigin, ...(pageDelivery ? { pageDelivery } : {}) } : {}),
      };
      const cookieChanged = this.cookieRevisions.get(id) !== current.revision;

      if (
        !prior ||
        prior.generation !== value.generation ||
        prior.status !== value.status ||
        prior.ownUserAgent !== value.ownUserAgent ||
        prior.userAgentOrigin !== value.userAgentOrigin ||
        prior.pageDelivery?.solver.id !== value.pageDelivery?.solver.id ||
        prior.pageDelivery?.until !== value.pageDelivery?.until ||
        cookieChanged
      ) {
        value.revision = (prior?.revision ?? 0) + 1;
        // Track the private comparison separately from the wire projection.
        this.cookieRevisions.set(id, current.revision);
        this.sessions.set(id, value);
        this.events.publish({ t: 'session', session: structuredClone(value) });
      }
    }
  }

  prune(): void {
    for (const [id, snapshot] of this.interventions) {
      if (isSettledInterventionState(snapshot.state) && snapshot.updatedAt + this.retention <= this.now()) {
        this.interventions.delete(id);
      }
    }
  }

  sessionSnapshots(): SessionSnapshot[] {
    return [...this.sessions.values()];
  }

  interventionSnapshots(): InterventionSnapshot[] {
    return [...this.interventions.values()];
  }

  cancelIntervention(id: string): void {
    const sessionId = this.interventions.get(id)?.sessionId;

    if (sessionId) this.bindings.get(sessionId)?.context.controls.cancelIntervention(id);
  }

  async retry(command: Extract<RunnerRequest, { of: 'retry-session' }>): Promise<SessionSnapshot> {
    const sessionId = command.sessionId;
    const binding = this.bindings.get(sessionId);

    if (!binding) {
      throw new RunnerError('SESSION_NOT_FOUND', 404, 'Session is unknown');
    }

    await binding.context.controls.retrySession(command.expectedGeneration);
    binding.references.clear();
    this.refresh();

    return structuredClone(this.sessions.get(sessionId)!);
  }

  async configure(command: Extract<RunnerRequest, { of: 'configure-session' }>): Promise<SessionSnapshot> {
    const sessionId = command.sessionId;
    const binding = this.bindings.get(sessionId);

    if (!binding) {
      throw new RunnerError('SESSION_NOT_FOUND', 404, 'Session is unknown');
    }

    await binding.context.controls.configure({
      expectedGeneration: command.expectedGeneration,
      userAgent: command.identity.userAgent,
      policy: command.identity.policy,
      cookies: command.cookies,
      replaceCookies: true,
    });
    binding.references.clear();
    this.refresh();

    return structuredClone(this.sessions.get(sessionId)!);
  }

  /** Stops following the bound contexts; projections stay until `clear`. */
  unsubscribeAll(): void {
    for (const unsubscribe of this.bindingSubscriptions.values()) {
      unsubscribe();
    }
  }

  clear(): void {
    this.bindings.clear();
    this.sessions.clear();
    this.interventions.clear();
  }

  private intervention(snapshot: InterventionSnapshot): void {
    const revision = this.bindings.get(snapshot.sessionId)?.revision;

    if (!revision) {
      return;
    }

    snapshot = { ...snapshot, ...(revision ? { sourceRevision: revision } : {}) };
    this.interventions.set(snapshot.id, structuredClone(snapshot));
    this.events.publish({ t: 'intervention', intervention: structuredClone(snapshot) });
    this.onIntervention(snapshot);
    this.refresh();
  }
}
