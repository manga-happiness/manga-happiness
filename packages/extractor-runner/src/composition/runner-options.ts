import type { StandaloneContext } from '@manga-happiness/source-runtime';
import type { RuntimeEventPublisher } from '../application/ports/runtime-event-publisher.js';
import type { ImageSink } from '../application/ports/image-sink.js';
import type { ProcessLog } from '../application/ports/process-log.js';
import type { BackendRelay } from '../infrastructure/relay/backend-relay.js';
import type { ContractLevel } from '@manga-happiness/runtime-protocol';

export interface RunnerOptions {
  packagesRoot: string;
  runtimeDirectory: string;
  workers: number;
  events: RuntimeEventPublisher;
  images: ImageSink;
  /** Diagnostics of the runtime itself, as `info`; never the protocol descriptor. */
  log: (line: string) => void;
  /**
   * Structured records of workers and sources, budgeted per source by the runner; without it
   * they go to [log] as plain text.
   */
  records?: ProcessLog;
  /** Solver bridge through the backend; without it, recovery needs no browser and fails cleanly. */
  relay?: BackendRelay;
  /** The User-Agent sessions share with the challenge browser; source operations wait for one. */
  userAgent?: string;
  /** Sources whose pages a solver may deliver when their site refuses the server. */
  pageDeliverySources?: readonly string[];
  /** Opens the main-thread session context of a source; tests inject their own. */
  openContext?: (sourceId: string, stateDirectory: string) => Promise<StandaloneContext>;
  /** Compiled worker entry; defaults to the one next to the runner. */
  workerScript?: URL;
  now?: () => number;
  maxOperations?: number;
  retentionMs?: number;
  defaultTimeoutMs?: number;
  /** The contract level agreed in the handshake; defaults to the newest this runner declares. */
  level?: ContractLevel;
}
