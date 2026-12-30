import type {
  BrowserController,
  BrowserIdentityBinding,
  OperationWait,
  SiteCheckBrowsers,
  SolverClient,
  StandaloneContext,
} from '@manga-happiness/source-runtime';
import type { SourceExecutor } from '../../application/ports/source-executor.js';
import type { SourceBinding } from '../../application/models/source-binding.js';
import type { ProcessLog } from '../../application/ports/process-log.js';

export interface RegistryOptions {
  /** Read-only root of the backend's immutable package store (`<root>/<hash>/files`). */
  packagesRoot: string;
  /** Writable runtime volume: sessions and browser profiles, by source. */
  runtimeDirectory: string;
  executor: SourceExecutor;
  log: ProcessLog;
  /** Intervention browsers and automatic resolution, relayed to solver processes by the backend. */
  browser: BrowserController & BrowserIdentityBinding;
  solver?: SolverClient;
  /** Browsers of the challenge solvers that pass the checks of a site. */
  siteChecks?: SiteCheckBrowsers;
  /** Opens the main-thread session context of a revision; tests inject their own. */
  openContext?: (sourceId: string, stateDirectory: string) => Promise<StandaloneContext>;
  onBinding?: (binding: SourceBinding) => void;
  onClosed?: (binding: SourceBinding) => void;
  onRevoking?: (sourceId: string, revision: string) => void;
  /** Wait class and deadline of a running operation, used by the solver queue. */
  waitOf?: (operationId: string) => OperationWait | undefined;
  /** The User-Agent sessions share with the challenge browser, when the backend already sent it. */
  userAgent?: string;
  /** Sources whose pages a solver may deliver when their site refuses the server. */
  pageDeliverySources?: readonly string[];
}
