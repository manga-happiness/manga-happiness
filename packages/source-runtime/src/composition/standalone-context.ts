import type { SourceContext } from '@manga-happiness/extractor-sdk';
import type { RuntimeSession } from '../domain/models/session/runtime-session.js';
import type { InterventionSnapshot } from '../domain/models/intervention/intervention-snapshot.js';
import type { IdentityUpdate } from '../domain/models/identity/identity-update.js';
import type { SolverReference } from '../domain/models/solver/solver-reference.js';

export interface StandaloneContext extends SourceContext {
  session: RuntimeSession;
  controls: {
    snapshot(): InterventionSnapshot[];
    subscribe(listener: (snapshot: InterventionSnapshot) => void): () => void;
    cancelOperation(operationId: string): void;
    cancelIntervention(id: string): boolean;
    /** True while the operation waits for or takes part in an automatic challenge resolution. */
    waitingForSolver(operationId: string): boolean;
    /** True while the operation waits for a person, whose intervention has its own deadline. */
    waitingForHuman(operationId: string): boolean;
    /** The solver that delivers pages of the source now, because its site refuses the server, and until when. */
    pageDelivery(): { solver: SolverReference; until: number } | undefined;
    configure(command: IdentityUpdate): Promise<void>;
    retrySession(expectedGeneration: number): Promise<void>;
  };
  close(): Promise<void>;
}
