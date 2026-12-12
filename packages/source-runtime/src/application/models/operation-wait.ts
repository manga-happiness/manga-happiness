import type { SolverWaitClass } from '../../domain/models/solver/solver-wait-class.js';

/** How the caller of an operation waits: class and absolute deadline (epoch ms), if any. */
export interface OperationWait {
  wait: SolverWaitClass;
  deadline?: number;
}
