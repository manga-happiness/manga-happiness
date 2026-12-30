import type { OperationWait } from './operation-wait.js';

/** The verification an automatic browser of a challenge solver is opened for. */
export interface SiteCheckOpening {
  url: string;
  /** The longest the source may use the browser. */
  timeoutMs: number;
  /** The wait of its operation: whoever waits on screen goes first and shares its time among the solvers left. */
  wait: OperationWait;
  /** The solvers this verification already tried. */
  exclude: readonly string[];
  language?: string;
}
