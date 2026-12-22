import type { OperationWait } from './operation-wait.js';

/** The automatic task a browser is opened for; a relayed browser waits for its slot by [wait]. */
export interface AutomaticBrowserOpening {
  url: string;
  timeoutMs: number;
  wait: OperationWait;
}
