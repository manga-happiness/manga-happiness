/** Major version of the private process contract; levels refine it inside the major. */
export const PROTOCOL_MAJOR = 1 as const;
/** Contract levels this definition declares, oldest first. The handshake picks one of them. */
export const CONTRACT_LEVELS = ['1.0', '1.1', '1.2', '1.3', '1.4', '1.5'] as const;
export type ContractLevel = (typeof CONTRACT_LEVELS)[number];
/**
 * First level of the chapter thumbnail (`Chapter.thumbnailUrl`, `getChapterThumbnail`), the automatic
 * browser task, `evaluate` and the `browserAutomation` capability. Earlier levels never carry them.
 */
export const LEVEL_1_2 = '1.2' as const satisfies ContractLevel;
/** First level that names the `language` a solver's browser opens in. */
export const LEVEL_1_3 = '1.3' as const satisfies ContractLevel;
/** First level with several challenge solvers (`exclude`, `solver`, `endpoint`) and pages delivered by one of them. */
export const LEVEL_1_4 = '1.4' as const satisfies ContractLevel;
/** Automatic browsers that pass a check of the site for a source. */
export const LEVEL_1_5 = '1.5' as const satisfies ContractLevel;
/** Largest binary payload a single `chunk` frame may carry. */
export const CHUNK_MAX_BYTES = 256 * 1024;
/** Largest frame, header and payload together. */
export const FRAME_MAX_BYTES = 2 * 1024 * 1024;
/** Requests answered by one `reply` or `error` frame with the same `rid`. */
export const REQUEST_KINDS = [
  'preferences',
  'save-preferences',
  'configure-session',
  'retry-session',
  'retry-source',
  'load-revision',
  'revoke-revision',
  'usage',
  'configure',
  'configure-network',
] as const;
export type RequestKind = (typeof REQUEST_KINDS)[number];
/** Checks of a site an automatic browser may pass (since level 1.5). */
export const SITE_CHECKS = ['turnstile'] as const;
export type SiteCheckName = (typeof SITE_CHECKS)[number];
/** The services with an API that passes them, as a request to the solver process names them. */
export const SITE_CHECK_SERVICES = ['TRAWL'] as const;
export type SiteCheckService = (typeof SITE_CHECK_SERVICES)[number];
/** `deliver-page` exists since level 1.4. */
export const SOLVER_REQUEST_KINDS = ['solve', 'open-browser', 'close-browser', 'browser', 'user-agent', 'deliver-page'] as const;
/**
 * Why a verification ended, published with its terminal state. `NO_LONGER_NEEDED`, `BROWSER_FAILED` and
 * `SERVER_BLOCKED` end in the `CANCELLED` state; the reason tells them apart. Since level 1.4 `PAGES_DELIVERED`, in
 * the `RESOLVED` state, says that the site still refuses the server and a solver delivers the source's pages.
 */
export const INTERVENTION_END_REASONS = [
  'RESOLVED',
  'EXPIRED',
  'NO_LONGER_NEEDED',
  'CANCELLED',
  'BROWSER_LOST',
  'BROWSER_FAILED',
  'SERVER_BLOCKED',
  'RUNNER_STOPPED',
  'PAGES_DELIVERED',
] as const;
export type InterventionEndReason = (typeof INTERVENTION_END_REASONS)[number];
export type SolverRequestKind = (typeof SOLVER_REQUEST_KINDS)[number];

export type JsonValue = null | boolean | number | string | JsonValue[] | JsonObject;
export interface JsonObject {
  [key: string]: JsonValue;
}
export const METHODS = [
  'getSearchManga',
  'getPopularManga',
  'getLatestUpdates',
  'getMangaUpdate',
  'getPageList',
  'getImage',
  'getCover',
  'getFilters',
  'getPreferences',
  'upstream-identity',
  'getChapterThumbnail',
] as const;
export type SourceMethod = (typeof METHODS)[number];
/** Methods a level added after `1.0`; a level below it never submits them. */
export const METHOD_LEVELS: Readonly<Partial<Record<SourceMethod, ContractLevel>>> = { getChapterThumbnail: LEVEL_1_2 };
/** Largest `evaluate` script, in UTF-8 bytes. */
export const EVALUATE_SCRIPT_MAX_BYTES = 64 * 1024;
/** Largest `evaluate` argument, as UTF-8 JSON. */
export const EVALUATE_ARGUMENT_MAX_BYTES = 64 * 1024;
/** Largest `evaluate` result, as UTF-8 JSON. */
export const EVALUATE_RESULT_MAX_BYTES = 1024 * 1024;
/** Why an `evaluate` call failed; the page's own error text never leaves the solver. */
export const EVALUATE_FAILURES = ['SCRIPT_ERROR', 'NOT_JSON', 'RESULT_TOO_LARGE', 'TIMEOUT'] as const;
export type EvaluateFailure = (typeof EVALUATE_FAILURES)[number];
/** Where a session's User-Agent comes from: shared with the challenge browser, set by an administrator or a solver's. */
export const USER_AGENT_ORIGINS = ['SHARED', 'OWN', 'SOLVER'] as const;
export type UserAgentOrigin = (typeof USER_AGENT_ORIGINS)[number];
/** Longest form a solver submits for a delivered page. */
export const PAGE_FORM_MAX_LENGTH = 64 * 1024;
/** A challenge solver of the backend's list, as the runner knows it: never its address. */
export interface SolverReference {
  id: string;
  name: string;
}
/** Who waits for an operation: a user on screen (bounded) or asynchronous work (unbounded). */
export const WAIT_CLASSES = ['interactive', 'background'] as const;
export type WaitClass = (typeof WAIT_CLASSES)[number];
/** Highest number of concurrent challenge resolutions (solver processes) the backend grants. */
export const CHALLENGE_SOLVER_MAX_CONCURRENT = 8;
export interface OperationCommand {
  t: 'submit';
  operationId: string;
  sourceId: string;
  sourceRevision: string;
  method: SourceMethod;
  input: JsonObject;
  sessionId?: string;
  generation?: number;
  timeoutMs?: number;
  wait: WaitClass;
}
export const OPERATION_STATES = [
  'RUNNING',
  'WAITING_FOR_HUMAN',
  'SUCCEEDED',
  'FAILED',
  'CANCELLED',
  'EXPIRED',
  'STREAMING',
  'STREAMED',
  'STREAM_FAILED',
] as const;
export type OperationState = (typeof OPERATION_STATES)[number];
export interface WireError {
  code: string;
  message: string;
  retryable: boolean;
  httpStatus?: number;
  /**
   * For `SERVER_BLOCKED`, when the source's pause of verifications ends; for `SOURCE_LIMITED`, when the site accepts the
   * action again (epoch milliseconds).
   */
  pausedUntil?: number;
}
export interface OperationSnapshot {
  operationId: string;
  sourceId: string;
  sourceRevision: string;
  method: SourceMethod;
  sessionId?: string;
  generation?: number;
  revision: number;
  state: OperationState;
  startedAt: number;
  updatedAt: number;
  expiresAt: number;
  interventionId?: string;
  result?: JsonValue;
  error?: WireError;
  stream?: { contentType: string; contentLength?: number };
}
export type OperationSummary = Omit<OperationSnapshot, 'result'>;
export interface SessionSnapshot {
  sourceRevision?: string;
  id: string;
  sourceId: string;
  generation: number;
  revision: number;
  status: string;
  /** The source uses a User-Agent of its own instead of the shared one, and skips the automatic solver. */
  ownUserAgent?: boolean;
  /** Since level 1.4. */
  userAgentOrigin?: UserAgentOrigin;
  /** Since level 1.4: the solver that delivers the source's pages while the site refuses the server, until `until`. */
  pageDelivery?: { solver: SolverReference; until: number };
}
export interface InterventionSnapshot {
  sourceRevision?: string;
  id: string;
  sessionId: string;
  sourceId: string;
  origin: string;
  reason: string;
  generation: number;
  operationIds: string[];
  state: string;
  revision: number;
  createdAt: number;
  updatedAt: number;
  expiresAt: number;
  lastError?: string;
  resultAvailable?: boolean;
  sessionValidated?: boolean;
  browserAvailable?: boolean;
  /** Why the verification ended; present once its state is terminal. */
  endReason?: InterventionEndReason;
}
export interface SourceInfo {
  id: string;
  name: string;
  language: string;
  version: string;
  capabilities: Record<string, boolean | 'offline' | 'online'>;
  sourceRevision: string;
}
export interface SessionIdentity {
  userAgent: string;
  policy: 'fixed' | 'allow-joint-update';
}
export interface NetworkProxy {
  host: string;
  port: number;
  username?: string;
  password?: string;
}
export interface SourceNetworkRoute {
  sourceId: string;
  routeId: string;
  proxy?: NetworkProxy;
}
export interface SolverIdentity extends SessionIdentity {
  proxy?: NetworkProxy;
}
export interface RunnerSettings {
  workers: number;
  heartbeatMs: number;
  maxChunkBytes: number;
  /** The User-Agent of the challenge browser, shared by every session without one of its own or of a solver. */
  userAgent?: string;
  /** Since level 1.4: the sources whose pages a solver may deliver when their site refuses the server. */
  pageDeliverySources?: string[];
}
/** Until level 1.3: the one FlareSolverr a solver process calls. Later levels name the solver in each request. */
export interface SolverSettings {
  flareSolverrUrl?: string;
  flareSolverrTimeoutMs: number;
}
export interface PackageManifest {
  manifestVersion: number;
  minimumSdk?: string;
  nsfw?: boolean;
  entrypoint: string;
  id: string;
  name: string;
  language: string;
  version: string;
  capabilities: {
    popular: boolean;
    latestUpdates: boolean;
    filters: boolean;
    dynamicFilters: boolean;
    preferences: boolean;
    browserVerification: boolean;
    imageUrlResolution: boolean;
    upstreamIdentity?: 'offline' | 'online';
    /** Since level 1.2: the source runs automatic browser tasks. */
    browserAutomation?: boolean;
  };
  upstream?: {
    repository: string;
    revision: string;
    path: string;
    sourceId?: string;
    license: string;
  };
  /** Accepted Tachiyomi/Mihon source IDs. */
  acceptedUpstreamSourceIds?: string[];
}
export interface RevisionLoad {
  operationId: string;
  sourceId: string;
  revision: string;
  hash: string;
  packageVersion: number;
  manifest: PackageManifest;
  /** Saved source preferences, applied to new calls of this revision. */
  preferences?: JsonObject;
}
export type BrowserCall =
  | { action: 'goto'; url: string }
  | { action: 'imageUrls' }
  | { action: 'observeResources'; observer: string }
  | {
      action: 'observeResponses';
      observer: string;
      filter: { urlPrefix: string; maxBodyBytes?: number; maxResponses?: number };
    }
  | { action: 'unobserve'; observer: string }
  | { action: 'cookies' }
  /** Whether the open page shows a challenge: the Cloudflare interstitial or a Turnstile widget. */
  | { action: 'challenge' }
  /** Since level 1.2: evaluates a function expression in the page's main world with an optional JSON argument. */
  | { action: 'evaluate'; script: string; argument?: JsonValue; timeoutMs: number }
  /** Since level 1.5: passes the check the open page shows, only in the browser of a site check. */
  | { action: 'pass'; check: SiteCheckName; timeoutMs: number };
/** What a browser call answers; `value` and `failure` answer `evaluate` (since level 1.2), `passed` answers `pass`. */
export type BrowserCallResult = {
  urls?: string[];
  delivery?: string;
  challenge?: boolean;
  value?: JsonValue;
  failure?: EvaluateFailure;
  passed?: boolean;
};
export type BrowserObservationMessage =
  | { kind: 'resource'; url: string; resourceType: string }
  | {
      kind: 'response';
      url: string;
      requestUrl: string;
      requestMethod: string;
      requestJson?: JsonValue;
      status: number;
      json?: JsonValue;
      error?: 'BODY_TOO_LARGE' | 'INVALID_JSON' | 'NOT_JSON' | 'UNAVAILABLE' | 'RESPONSE_LIMIT';
    };
/** A browser for an intervention: a person may drive it (`human`). */
export interface InterventionBrowserRequest {
  browser: string;
  sourceId: string;
  sessionId: string;
  sessionGeneration: number;
  interventionId: string;
  url: string;
  identity: SolverIdentity;
  human: boolean;
  timeoutMs: number;
  seed?: string;
  /** Since level 1.3: the language of the source, which the browser asks sites for. */
  language?: string;
}
/**
 * Since level 1.2: a browser for an automatic task of a source. Nobody drives it, it belongs to no
 * intervention and waits for its solver slot by the wait class of the operation that asked for it.
 */
export interface AutomaticBrowserRequest {
  browser: string;
  sourceId: string;
  sessionId: string;
  sessionGeneration: number;
  url: string;
  identity: SolverIdentity;
  human: false;
  timeoutMs: number;
  seed?: string;
  /** Since level 1.3, as in an intervention's browser. */
  language?: string;
}
/** Since level 1.5: the automatic browser of a challenge solver, in which a source passes a check of its site. */
export interface SiteCheckBrowserRequest extends AutomaticBrowserRequest {
  siteCheck: true;
  /** The solvers this verification already tried. */
  exclude: string[];
}
/** The same browser as the solver process opens it: the service that has it, by its API and address. */
export interface ServiceBrowserRequest extends AutomaticBrowserRequest {
  service: SiteCheckService;
  endpoint: string;
}
export type BrowserSessionRequest = InterventionBrowserRequest | AutomaticBrowserRequest;

/** Backend → runner requests, answered by one `reply` or `error` frame with the same `rid`. */
export type RunnerRequest = { t: 'request'; rid: number } & (
  | { of: 'preferences'; sourceId: string; revision: string }
  | { of: 'save-preferences'; sourceId: string; revision: string; values: JsonObject }
  | {
      of: 'configure-session';
      sessionId: string;
      expectedGeneration: number;
      identity: SessionIdentity;
      cookies: { url: string; cookie: string }[];
    }
  | { of: 'retry-session'; sessionId: string; expectedGeneration: number }
  /** Opens the source's session in this generation if needed, then retries it like `retry-session`. */
  | { of: 'retry-source'; sourceId: string; revision: string }
  | ({ of: 'load-revision' } & RevisionLoad)
  | { of: 'revoke-revision'; operationId: string; sourceId: string; revision: string; uninstall: boolean }
  | { of: 'usage' }
  | { of: 'configure'; settings: RunnerSettings }
  | { of: 'configure-network'; routes: SourceNetworkRoute[] }
);

/** The request of a delivered page: a `GET`, or a `POST` of a form. */
export type PageRequest = { url: string; method: 'GET' } | { url: string; method: 'POST'; form: string };

export type SolverRequestMessage = { t: 'request'; rid: number } &
  /** `endpoint` (since level 1.4) is the address of the solver to call. */
  (
    | { of: 'solve'; sourceId: string; url: string; identity: SolverIdentity; timeoutMs: number; seed?: string; endpoint?: string }
    | ({ of: 'deliver-page'; sourceId: string; identity: SolverIdentity; timeoutMs: number; seed?: string; endpoint: string } & PageRequest)
    | ({ of: 'open-browser' } & (BrowserSessionRequest | ServiceBrowserRequest))
    | { of: 'close-browser'; browser: string; collectCookies: boolean }
    | { of: 'browser'; browser: string; request: BrowserCall }
    | { of: 'user-agent' }
  );

/** Every JSON frame header the backend writes to the runner. */
export type RunnerDownMessage =
  | { t: 'welcome'; level: ContractLevel; generation: number; packagesRoot: string; settings: RunnerSettings }
  | OperationCommand
  | { t: 'cancel' | 'pause' | 'resume'; op: string }
  | { t: 'cancel-intervention'; interventionId: string }
  | RunnerRequest
  /**
   * `challenge`: whether the solver met a challenge (its solution carried `cf_clearance`). `solver` (since level 1.4)
   * is the one that answered.
   */
  | { t: 'solver-granted'; request: string; userAgent: string; delivery: string; challenge?: boolean; solver?: SolverReference }
  /** Since level 1.4 `solver` is the one that failed; without it no solver was left to try. */
  | { t: 'solver-failed'; request: string; error: WireError; solver?: SolverReference }
  /** Since level 1.4: one-use delivery files with the page (`page`) and its cookies (`delivery`). */
  | { t: 'page-ready'; request: string; page: string; delivery: string }
  /** Since level 1.5 the browser of a site check names its solver and the User-Agent it presents. */
  | { t: 'browser-opened'; browser: string; solver?: SolverReference; userAgent?: string }
  | { t: 'browser-result'; call: string; result: BrowserCallResult }
  | { t: 'browser-error'; call: string; error: WireError }
  | { t: 'browser-observation'; browser: string; observer: string; observation: BrowserObservationMessage; decision?: string }
  /**
   * `error` (since level 1.2) says why an automatic browser never opened: no slot in time or no solver. In a site check
   * `solver` (since level 1.5) is the one that failed; without it no solver was left to try.
   */
  | { t: 'browser-closed'; browser: string; delivery: string | null; lost: boolean; error?: WireError; solver?: SolverReference };

/** Every JSON frame header the runner writes to the backend. */
export type RunnerUpMessage =
  | { t: 'hello'; role: 'runner'; version: string; contract: ContractLevel[]; manifestVersions: number[]; sdkVersion?: string }
  | { t: 'ready' }
  | { t: 'heartbeat'; at: number; rss?: number; operations?: number }
  | { t: 'operation'; operation: OperationSnapshot }
  | { t: 'chunk'; op: string; n: number }
  | { t: 'stream-end'; op: string; bytes: number }
  | { t: 'session'; session: SessionSnapshot }
  | { t: 'intervention'; intervention: InterventionSnapshot }
  | { t: 'reply'; rid: number; of: RequestKind; data: JsonValue }
  | { t: 'error'; rid: number; error: WireError }
  | {
      t: 'need-solver';
      request: string;
      sourceId: string;
      sessionId: string;
      sessionGeneration: number;
      interventionId: string;
      url: string;
      identity: SolverIdentity;
      wait: WaitClass;
      deadline?: number;
      seed?: string;
      /** Since level 1.4: the solvers this verification already tried. */
      exclude?: string[];
    }
  /** Since level 1.4: a page the solver `solver` (its id) requests for the source; `release-solver` cancels it. */
  | ({
      t: 'need-page';
      request: string;
      sourceId: string;
      sessionId: string;
      sessionGeneration: number;
      identity: SolverIdentity;
      solver: string;
      wait: WaitClass;
      deadline?: number;
      seed?: string;
    } & PageRequest)
  | { t: 'release-solver'; request: string }
  | ({ t: 'open-browser' } & InterventionBrowserRequest)
  /** Since level 1.2; `deadline` bounds an interactive wait for the slot (epoch milliseconds). */
  | ({ t: 'open-browser' } & AutomaticBrowserRequest & { wait: WaitClass; deadline?: number })
  /** Since level 1.5. */
  | ({ t: 'open-browser' } & SiteCheckBrowserRequest & { wait: WaitClass; deadline?: number })
  | { t: 'browser-call'; call: string; browser: string; request: BrowserCall }
  | { t: 'close-browser'; browser: string }
  | { t: 'browser-decision'; browser: string; decision: string; abort: boolean };

export type SolverUpMessage =
  | { t: 'hello'; role: 'solver'; version: string; contract: ContractLevel[] }
  | { t: 'ready' }
  | { t: 'heartbeat'; at: number; rss?: number; operations?: number }
  | { t: 'reply'; rid: number; of: SolverRequestKind; data: JsonValue }
  | { t: 'error'; rid: number; error: WireError }
  | { t: 'browser-observation'; browser: string; observer: string; observation: BrowserObservationMessage; decision?: string }
  | { t: 'browser-lost'; browser: string };

export type SolverDownMessage =
  /** `settings` until level 1.3. */
  | { t: 'welcome'; level: ContractLevel; settings?: SolverSettings }
  | SolverRequestMessage
  | { t: 'browser-decision'; browser: string; decision: string; abort: boolean };

/** Version of the stderr log line format, independent of the agreed contract level. */
export const LOG_LINE_VERSION = 1 as const;
/** Severities of a process log line, lowest first. */
export const LOG_LEVELS = ['trace', 'debug', 'info', 'warn', 'error'] as const;
export type LogLevel = (typeof LOG_LEVELS)[number];
/** Runtime context keys the backend accepts; any other key is discarded. Sources never set them. */
export const LOG_CONTEXT_KEYS = ['source', 'op', 'worker', 'wait', 'slot', 'job', 'check', 'intervention'] as const;
export type LogContextKey = (typeof LOG_CONTEXT_KEYS)[number];
/** Most tags one log line carries. */
export const LOG_TAGS_MAX = 8;
/** Longest message of one log line, in characters. */
export const LOG_MESSAGE_MAX = 16 * 1024;
/** Format of a tag or context key: a lowercase letter, then lowercase letters, digits or hyphens. */
export const LOG_KEY_PATTERN = '^[a-z][a-z0-9-]{0,31}$';
/** Longest tag value, in characters. */
export const LOG_TAG_VALUE_MAX = 64;
/** Longest context value, in characters. */
export const LOG_CONTEXT_VALUE_MAX = 200;

/**
 * One structured record a process writes to stderr, one JSON object per line. Never a protocol
 * frame: the backend owns origin and process label, `ctx` comes only from the runtime and `tags`
 * from the source.
 */
export interface ProcessLogLine {
  v: typeof LOG_LINE_VERSION;
  t: string;
  l: LogLevel;
  m: string;
  ctx?: Partial<Record<LogContextKey, string>>;
  tags?: Record<string, string>;
}
