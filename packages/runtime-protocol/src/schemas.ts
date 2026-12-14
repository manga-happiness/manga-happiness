import {
  CHUNK_MAX_BYTES,
  CONTRACT_LEVELS,
  INTERVENTION_END_REASONS,
  LOG_CONTEXT_KEYS,
  LOG_CONTEXT_VALUE_MAX,
  LOG_KEY_PATTERN,
  LOG_LEVELS,
  LOG_LINE_VERSION,
  LOG_MESSAGE_MAX,
  LOG_TAG_VALUE_MAX,
  LOG_TAGS_MAX,
  METHODS,
  OPERATION_STATES,
  PROTOCOL_MAJOR,
  REQUEST_KINDS,
  SOLVER_REQUEST_KINDS,
  WAIT_CLASSES,
} from './types.js';

type Schema = Record<string, unknown>;

const text = { type: 'string', minLength: 1, maxLength: 8192 };
const id = { type: 'string', minLength: 1, maxLength: 128, pattern: '^[A-Za-z0-9_.:-]+$' };
const sourceId = { ...id, maxLength: 200, pattern: '^[A-Za-z0-9][A-Za-z0-9._-]*$' };
const sourceRevision = { ...sourceId };
const hash = { type: 'string', pattern: '^[a-f0-9]{64}$' };
const uint = { type: 'integer', minimum: 0, maximum: Number.MAX_SAFE_INTEGER };
const positive = { ...uint, minimum: 1 };
const boolean = { type: 'boolean' };
const url = { ...text, pattern: '^https?://' };
const level = { enum: CONTRACT_LEVELS };
const advertisedLevel = { type: 'string', maxLength: 32, pattern: '^[0-9]+\\.[0-9]+$' };
const semver = { type: 'string', maxLength: 64, pattern: '^[0-9]+\\.[0-9]+\\.[0-9]+(?:-[0-9A-Za-z.-]+)?$' };
/** Opaque name of a one-use file in the runtime delivery directory; never a path. */
const delivery = { type: 'string', pattern: '^[a-f0-9]{32}$' };
const rid = positive;
const ref = (name: string) => ({ $ref: `#/$defs/${name}` });
const list = (items: Schema, maximum = 10000) => ({ type: 'array', items, maxItems: maximum });
const object = (properties: Record<string, Schema>, required = Object.keys(properties)): Schema => ({
  type: 'object',
  properties,
  required,
  additionalProperties: false,
});
/** A message: its type tag `t` plus its own fields, closed against undeclared properties. */
const message = (type: string, properties: Record<string, Schema> = {}, required = Object.keys(properties)): Schema =>
  object({ t: { const: type }, ...properties }, ['t', ...required]);
const metadata = { type: 'object', additionalProperties: ref('Json') };
const reference = { sourceId, id: text, url, metadata };
const manga = object(
  {
    ...reference,
    title: text,
    alternateTitles: list(text),
    coverUrl: url,
    description: { type: 'string' },
    authors: list(text),
    artists: list(text),
    genres: list(text),
    status: { enum: ['ongoing', 'completed', 'hiatus', 'cancelled', 'unknown'] },
  },
  ['sourceId', 'id', 'url', 'metadata', 'title'],
);
const chapter = object(
  {
    ...reference,
    mangaId: text,
    name: { type: 'string' },
    number: text,
    scanlator: { type: 'string' },
    uploadedAt: text,
    commentsUrl: url,
  },
  ['sourceId', 'id', 'url', 'metadata', 'mangaId', 'name'],
);
const page = object({ ...reference, chapterId: text, index: uint, imageUrl: url }, [
  'sourceId',
  'id',
  'url',
  'metadata',
  'chapterId',
  'index',
]);
const upstreamIdentityMode = { enum: ['offline', 'online'] };
const upstreamChapter = object({ url: text, name: text, number: text, scanlator: text }, ['url']);
const upstreamWork = object({ key: text, url: text, title: text, chapters: list(upstreamChapter) }, ['key', 'url', 'chapters']);
const localWork = object({ key: text, manga: ref('Manga'), chapters: list(ref('Chapter')) });
/** Tachiyomi/Mihon source ID: the canonical decimal of a signed 64-bit integer. */
const upstreamSourceId = { type: 'string', maxLength: 20, pattern: '^(0|-?[1-9][0-9]{0,18})$' };

/**
 * Input of `upstream-identity`. Since level 4.1 `toLocal` may carry the backup's `upstreamSourceId`, the
 * Tachiyomi/Mihon ID of the works it converts, so a source can read the URL layout of that ID.
 */
function upstreamIdentityInput(): Schema {
  return {
    oneOf: ['toLocal', 'toUpstream'].map((direction) =>
      object(
        {
          mode: upstreamIdentityMode,
          direction: { const: direction },
          ...(direction === 'toLocal' ? { upstreamSourceId } : {}),
          works: list(direction === 'toLocal' ? upstreamWork : localWork, 500),
        },
        ['mode', 'direction', 'works'],
      ),
    ),
  };
}

const localChapterMatch = {
  oneOf: [
    object({ url: text, chapter: object({ id: text }) }),
    object({ url: text, number: text }),
    object({ url: text, unmatched: { const: true } }),
  ],
};
const localWorkMatch = object({
  key: text,
  manga: { anyOf: [object({ id: text, title: text, url, metadata }, ['id']), { type: 'null' }] },
  chapters: list(localChapterMatch),
});
const upstreamUrl = { anyOf: [text, { type: 'null' }] };
const upstreamWorkMatch = object({ key: text, url: upstreamUrl, chapters: list(object({ id: text, url: upstreamUrl })) });
const upstreamIdentityResult = {
  oneOf: ['toLocal', 'toUpstream'].map((direction) =>
    object({ direction: { const: direction }, works: list(direction === 'toLocal' ? localWorkMatch : upstreamWorkMatch, 500) }),
  ),
};
/** Fields of an operation submission; `submit` adds the message tag. */
const commandBase = {
  operationId: id,
  sourceId,
  sourceRevision,
  method: { enum: METHODS },
  sessionId: id,
  generation: positive,
  timeoutMs: { type: 'integer', minimum: 100, maximum: 300000 },
  wait: { enum: WAIT_CLASSES },
};
const inputs: Record<string, Schema> = {
  getSearchManga: object({ page: positive, query: { type: 'string', maxLength: 4096 }, filters: metadata }, ['page']),
  getPopularManga: object({ page: positive }),
  getLatestUpdates: object({ page: positive }),
  getMangaUpdate: object(
    {
      manga: ref('Manga'),
      chapters: list(ref('Chapter')),
      fetchDetails: boolean,
      fetchChapters: boolean,
    },
    ['manga', 'fetchDetails', 'fetchChapters'],
  ),
  getPageList: object({ chapter: ref('Chapter') }),
  getImage: object({ page: ref('Page') }),
  getCover: object({ manga: ref('Manga') }),
  getFilters: object({}),
  getPreferences: object({}),
};
const requiredCommand = ['operationId', 'sourceId', 'sourceRevision', 'method', 'input', 'wait'];
const regularMethods = METHODS.filter((method) => method !== 'upstream-identity');
const sessionlessCommand = withoutSession(commandBase);
const error = object(
  {
    code: { ...text, maxLength: 128, pattern: '^[A-Z_]+$' },
    message: { ...text, maxLength: 256 },
    retryable: boolean,
    httpStatus: { type: 'integer', minimum: 100, maximum: 599 },
    /** For `SERVER_BLOCKED`: when the source's pause of verifications ends (epoch milliseconds). */
    pausedUntil: uint,
  },
  ['code', 'message', 'retryable'],
);
const operationProperties = {
  operationId: id,
  sourceId,
  sourceRevision,
  method: { enum: METHODS },
  sessionId: id,
  generation: positive,
  revision: positive,
  state: { enum: OPERATION_STATES },
  startedAt: uint,
  updatedAt: uint,
  expiresAt: uint,
  interventionId: id,
  error: ref('Error'),
  stream: object({ contentType: { ...text, pattern: '^image/' }, contentLength: uint }, ['contentType']),
};
const operationRequired = [
  'operationId',
  'sourceId',
  'sourceRevision',
  'method',
  'sessionId',
  'generation',
  'revision',
  'state',
  'startedAt',
  'updatedAt',
  'expiresAt',
];
const sessionlessOperation = withoutSession(operationProperties);
const requireNoSession = operationRequired.filter((field) => field !== 'sessionId' && field !== 'generation');

/** Operation state as the runner publishes it: summaries carry no result. */
function operationSchema(includeResult: boolean): Schema {
  const result = includeResult ? { result: ref('Json') } : {};
  const identity = {
    method: { const: 'upstream-identity' },
    state: { enum: ['RUNNING', 'WAITING_FOR_HUMAN', 'SUCCEEDED', 'FAILED', 'CANCELLED', 'EXPIRED'] },
    ...(includeResult ? { result: upstreamIdentityResult } : {}),
  };

  return {
    oneOf: [
      object({ ...operationProperties, ...result, method: { enum: regularMethods } }, operationRequired),
      object({ ...operationProperties, ...identity }, operationRequired),
      object(
        { ...sessionlessOperation, ...identity, state: { enum: ['RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED', 'EXPIRED'] } },
        requireNoSession,
      ),
    ],
  };
}

const session = object(
  {
    sourceRevision,
    id,
    sourceId,
    generation: positive,
    revision: uint,
    status: {
      enum: [
        'UNVALIDATED',
        'ACTIVE',
        'AUTO_SOLVING',
        'VALIDATING',
        'WAITING_FOR_BROWSER',
        'WAITING_FOR_HUMAN',
        'EXPIRED',
        'CANCELLED',
        'BROWSER_LOST',
      ],
    },
    /** The source uses a User-Agent of its own instead of the shared one, and skips the automatic solver. */
    ownUserAgent: boolean,
  },
  ['id', 'sourceId', 'generation', 'revision', 'status'],
);
const intervention = object(
  {
    sourceRevision,
    id,
    sessionId: id,
    sourceId,
    origin: url,
    reason: text,
    generation: positive,
    operationIds: list(id, 1000),
    state: {
      enum: ['AUTO_SOLVING', 'WAITING_FOR_BROWSER', 'WAITING_FOR_HUMAN', 'VALIDATING', 'RESOLVED', 'EXPIRED', 'CANCELLED', 'BROWSER_LOST'],
    },
    revision: positive,
    createdAt: uint,
    updatedAt: uint,
    expiresAt: uint,
    lastError: text,
    resultAvailable: boolean,
    sessionValidated: boolean,
    browserAvailable: boolean,
    /** Why the verification ended; present once its state is terminal. */
    endReason: { enum: [...INTERVENTION_END_REASONS] },
  },
  [
    'id',
    'sessionId',
    'sourceId',
    'origin',
    'reason',
    'generation',
    'operationIds',
    'state',
    'revision',
    'createdAt',
    'updatedAt',
    'expiresAt',
  ],
);
const booleanCapabilities = Object.fromEntries(
  ['popular', 'latestUpdates', 'filters', 'dynamicFilters', 'preferences', 'browserVerification', 'imageUrlResolution'].map((name) => [
    name,
    boolean,
  ]),
);
const capabilities = object({ ...booleanCapabilities, upstreamIdentity: upstreamIdentityMode }, Object.keys(booleanCapabilities));
const proxy = object(
  {
    host: { ...text, maxLength: 255 },
    port: { type: 'integer', minimum: 1, maximum: 65535 },
    username: { ...text, maxLength: 1024 },
    password: { ...text, maxLength: 4096 },
  },
  ['host', 'port'],
);

proxy.dependentRequired = { username: ['password'], password: ['username'] };
const identityFields = {
  userAgent: { ...text, maxLength: 1024 },
  policy: { enum: ['fixed', 'allow-joint-update'] },
};
const identity = object(identityFields);
const solverIdentity = object(
  {
    ...identityFields,
    proxy,
  },
  ['userAgent', 'policy'],
);
const revisionLoad = {
  operationId: id,
  sourceId,
  revision: sourceRevision,
  hash,
  packageVersion: positive,
  manifest: ref('PackageManifest'),
};
const runnerSettings = object(
  {
    /** Worker threads in use, already clamped by the backend to the processors available. */
    workers: { type: 'integer', minimum: 1, maximum: 1024 },
    /** Heartbeat period the backend's watchdog expects. */
    heartbeatMs: { type: 'integer', minimum: 100, maximum: 60000 },
    /** Largest image chunk the backend accepts. */
    maxChunkBytes: { type: 'integer', minimum: 1024, maximum: CHUNK_MAX_BYTES },
    /**
     * The User-Agent every session without one of its own shares with FlareSolverr and the challenge
     * browser. Until the runner has one it refuses source operations.
     */
    userAgent: { ...text, maxLength: 1024 },
  },
  ['workers', 'heartbeatMs', 'maxChunkBytes'],
);
const solverSettings = object(
  {
    flareSolverrUrl: url,
    flareSolverrTimeoutMs: { type: 'integer', minimum: 1000, maximum: 600000 },
  },
  ['flareSolverrTimeoutMs'],
);
const browserCall = {
  oneOf: [
    object({ action: { const: 'goto' }, url }),
    object({ action: { const: 'imageUrls' } }),
    object({ action: { const: 'observeResources' }, observer: id }),
    object({
      action: { const: 'observeResponses' },
      observer: id,
      filter: object(
        {
          urlPrefix: url,
          maxBodyBytes: { type: 'integer', minimum: 1, maximum: 1024 * 1024 },
          maxResponses: { type: 'integer', minimum: 1, maximum: 1000 },
        },
        ['urlPrefix'],
      ),
    }),
    object({ action: { const: 'unobserve' }, observer: id }),
    /** Writes the browser's cookies to a one-use delivery file for the runner. */
    object({ action: { const: 'cookies' } }),
    /** Whether the open page shows a challenge: the Cloudflare interstitial or a Turnstile widget. */
    object({ action: { const: 'challenge' } }),
  ],
};
const browserObservation = {
  oneOf: [
    object({ kind: { const: 'resource' }, url: text, resourceType: { ...text, maxLength: 64 } }),
    object(
      {
        kind: { const: 'response' },
        url: text,
        requestUrl: text,
        requestMethod: { ...text, maxLength: 16 },
        requestJson: ref('Json'),
        status: { type: 'integer', minimum: 0, maximum: 999 },
        json: ref('Json'),
        error: { enum: ['BODY_TOO_LARGE', 'INVALID_JSON', 'NOT_JSON', 'UNAVAILABLE', 'RESPONSE_LIMIT'] },
      },
      ['kind', 'url', 'requestUrl', 'requestMethod', 'status'],
    ),
  ],
};
/** Browser session the backend opens in a solver process for a recovery. */
const browserSession = {
  browser: id,
  sourceId,
  sessionId: id,
  sessionGeneration: positive,
  interventionId: id,
  url,
  identity: solverIdentity,
  /** Whether a person drives this browser through the remote desktop. */
  human: boolean,
  timeoutMs: { type: 'integer', minimum: 1000, maximum: 3600000 },
  /** One-use delivery file with the session cookies the browser starts with. */
  seed: delivery,
};
const browserSessionRequired = Object.keys(browserSession).filter((key) => key !== 'seed');

const replies: Record<(typeof REQUEST_KINDS)[number], Schema> = {
  preferences: ref('Preferences'),
  'save-preferences': ref('Preferences'),
  'configure-session': ref('Session'),
  'retry-session': ref('Session'),
  'retry-source': ref('Session'),
  'load-revision': object({ sourceId, revision: sourceRevision, source: ref('Source') }),
  'revoke-revision': object({ sourceId, revision: sourceRevision }),
  usage: object({ revisions: list(object({ sourceId, sourceRevision, activeLeases: uint, draining: boolean })) }),
  configure: runnerSettings,
  'configure-network': object({}),
};

const solverReplies: Record<(typeof SOLVER_REQUEST_KINDS)[number], Schema> = {
  /** `challenge`: whether FlareSolverr met a challenge, which its solution shows with `cf_clearance`. */
  solve: object({ userAgent: { ...text, maxLength: 1024 }, delivery, challenge: boolean }, ['userAgent', 'delivery']),
  'open-browser': object({ browser: id, vnc: boolean }),
  'close-browser': object({ browser: id, delivery: { anyOf: [delivery, { type: 'null' }] } }),
  browser: object({ urls: list(text, 2000), delivery, challenge: boolean }, []),
  /** FlareSolverr's own User-Agent, or the challenge browser's when FlareSolverr is not configured or not reachable. */
  'user-agent': object({ userAgent: { ...text, maxLength: 1024 }, origin: { enum: ['flaresolverr', 'browser'] } }),
};

/** Manifest of a revision to load. Since level 4.1 it may declare `acceptedUpstreamSourceIds`. */
function packageManifest(): Schema {
  return object(
    {
      manifestVersion: positive,
      minimumSdk: text,
      nsfw: boolean,
      entrypoint: text,
      id: sourceId,
      name: text,
      language: text,
      version: text,
      capabilities,
      upstream: object({ repository: text, revision: text, path: text, sourceId: text, license: text }, [
        'repository',
        'revision',
        'path',
        'license',
      ]),
      acceptedUpstreamSourceIds: { ...list(upstreamSourceId, 16), minItems: 1, uniqueItems: true },
    },
    ['manifestVersion', 'entrypoint', 'id', 'name', 'language', 'version', 'capabilities'],
  );
}

/** Operation submissions; level 4.1 lets `toLocal` carry the backup's upstream source ID. */
function submit(): Schema {
  return {
    oneOf: [
      ...regularMethods.map((method) =>
        message('submit', { ...commandBase, method: { const: method }, input: inputs[method]! }, requiredCommand),
      ),
      ...['offline', 'online'].map((mode) =>
        message(
          'submit',
          {
            ...(mode === 'offline' ? sessionlessCommand : commandBase),
            method: { const: 'upstream-identity' },
            input: { ...upstreamIdentityInput(), type: 'object', properties: { mode: { const: mode } } },
          },
          requiredCommand,
        ),
      ),
    ],
  };
}

/** Backend requests to the runner; level 4.1 loads manifests that declare accepted upstream source IDs. */
function request(): Schema {
  return {
    oneOf: [
      message('request', { rid, of: { const: 'preferences' }, sourceId, revision: sourceRevision }),
      message('request', { rid, of: { const: 'save-preferences' }, sourceId, revision: sourceRevision, values: metadata }),
      message('request', {
        rid,
        of: { const: 'configure-session' },
        sessionId: id,
        expectedGeneration: positive,
        identity,
        cookies: list(object({ url, cookie: { ...text, maxLength: 16384 } }), 1000),
      }),
      message('request', { rid, of: { const: 'retry-session' }, sessionId: id, expectedGeneration: positive }),
      message('request', { rid, of: { const: 'retry-source' }, sourceId, revision: sourceRevision }),
      message('request', { rid, of: { const: 'load-revision' }, ...revisionLoad, preferences: metadata }, [
        'rid',
        'of',
        ...Object.keys(revisionLoad),
      ]),
      message('request', {
        rid,
        of: { const: 'revoke-revision' },
        operationId: id,
        sourceId,
        revision: sourceRevision,
        /** Uninstalling also deletes the source's session and browser profile state. */
        uninstall: boolean,
      }),
      message('request', { rid, of: { const: 'usage' } }),
      message('request', { rid, of: { const: 'configure' }, settings: ref('RunnerSettings') }),
      message('request', {
        rid,
        of: { const: 'configure-network' },
        routes: list(object({ sourceId, routeId: id, proxy }, ['sourceId', 'routeId'])),
      }),
    ],
  };
}

export const definitions: Record<string, Schema> = {
  PackageManifest: packageManifest(),
  Json: {
    anyOf: [
      { type: 'null' },
      boolean,
      { type: 'number' },
      { type: 'string' },
      list(ref('Json')),
      { type: 'object', additionalProperties: ref('Json') },
    ],
  },
  Manga: manga,
  Chapter: chapter,
  Page: page,
  Error: error,
  Source: object({ id: sourceId, name: text, language: text, version: text, capabilities, sourceRevision }),
  Preferences: object({ sourceId, values: metadata, definitions: list(metadata, 1000) }),
  Session: session,
  Intervention: intervention,
  Operation: operationSchema(true),
  OperationSummary: operationSchema(false),
  RunnerSettings: runnerSettings,

  // Runner → backend.
  Hello: message(
    'hello',
    {
      role: { const: 'runner' },
      version: semver,
      contract: { ...list(advertisedLevel, 64), minItems: 1 },
      manifestVersions: { ...list(positive, 64), minItems: 1 },
      sdkVersion: semver,
    },
    ['role', 'version', 'contract', 'manifestVersions'],
  ),
  Ready: message('ready'),
  Heartbeat: message('heartbeat', { at: uint, rss: uint, operations: uint }, ['at']),
  OperationMessage: message('operation', { operation: ref('Operation') }),
  Chunk: message('chunk', { op: id, n: { type: 'integer', minimum: 1, maximum: CHUNK_MAX_BYTES } }),
  StreamEnd: message('stream-end', { op: id, bytes: uint }),
  SessionMessage: message('session', { session: ref('Session') }),
  InterventionMessage: message('intervention', { intervention: ref('Intervention') }),
  Reply: {
    oneOf: Object.entries(replies).map(([kind, data]) => message('reply', { rid, of: { const: kind }, data })),
  },
  Failure: message('error', { rid, error: ref('Error') }),
  NeedSolver: message(
    'need-solver',
    {
      request: id,
      sourceId,
      sessionId: id,
      sessionGeneration: positive,
      interventionId: id,
      url,
      identity: solverIdentity,
      wait: { enum: WAIT_CLASSES },
      /** Epoch milliseconds after which an interactive wait no longer accepts a slot. */
      deadline: uint,
      /** One-use delivery file with the session cookies the solver sends to FlareSolverr. */
      seed: delivery,
    },
    ['request', 'sourceId', 'sessionId', 'sessionGeneration', 'interventionId', 'url', 'identity', 'wait'],
  ),
  ReleaseSolver: message('release-solver', { request: id }),
  OpenBrowser: message('open-browser', browserSession, browserSessionRequired),
  BrowserCall: message('browser-call', { call: id, browser: id, request: browserCall }),
  CloseBrowser: message('close-browser', { browser: id }),

  // Backend → runner.
  Welcome: message('welcome', {
    level,
    generation: positive,
    /** Read-only root of the immutable package store, as the runner sees it. */
    packagesRoot: text,
    settings: ref('RunnerSettings'),
  }),
  Submit: submit(),
  Cancel: message('cancel', { op: id }),
  CancelIntervention: message('cancel-intervention', { interventionId: id }),
  Pause: message('pause', { op: id }),
  Resume: message('resume', { op: id }),
  Request: request(),
  SolverGranted: message('solver-granted', { request: id, userAgent: { ...text, maxLength: 1024 }, delivery, challenge: boolean }, [
    'request',
    'userAgent',
    'delivery',
  ]),
  SolverFailed: message('solver-failed', { request: id, error: ref('Error') }),
  BrowserOpened: message('browser-opened', { browser: id }),
  BrowserResult: message('browser-result', { call: id, result: solverReplies.browser }),
  BrowserError: message('browser-error', { call: id, error: ref('Error') }),
  BrowserObservation: message('browser-observation', { browser: id, observer: id, observation: browserObservation, decision: id }, [
    'browser',
    'observer',
    'observation',
  ]),
  BrowserClosed: message('browser-closed', { browser: id, delivery: { anyOf: [delivery, { type: 'null' }] }, lost: boolean }),

  // Solver process. It never loads source code: the backend relays browser calls to it.
  SolverHello: message('hello', {
    role: { const: 'solver' },
    version: semver,
    contract: { ...list(advertisedLevel, 64), minItems: 1 },
  }),
  SolverWelcome: message('welcome', { level, settings: solverSettings }),
  SolverRequest: {
    oneOf: [
      message(
        'request',
        {
          rid,
          of: { const: 'solve' },
          sourceId,
          url,
          identity: solverIdentity,
          timeoutMs: { type: 'integer', minimum: 1000, maximum: 600000 },
          seed: delivery,
        },
        ['rid', 'of', 'sourceId', 'url', 'identity', 'timeoutMs'],
      ),
      message('request', { rid, of: { const: 'open-browser' }, ...browserSession }, ['rid', 'of', ...browserSessionRequired]),
      message('request', { rid, of: { const: 'close-browser' }, browser: id, collectCookies: boolean }),
      message('request', { rid, of: { const: 'browser' }, browser: id, request: browserCall }),
      message('request', { rid, of: { const: 'user-agent' } }),
    ],
  },
  SolverReply: {
    oneOf: Object.entries(solverReplies).map(([kind, data]) => message('reply', { rid, of: { const: kind }, data })),
  },
  /**
   * A resource observation with `decision` holds the browser request until the backend relays the
   * source's `browser-decision`; without an answer in time the request continues.
   */
  SolverObservation: message('browser-observation', { browser: id, observer: id, observation: browserObservation, decision: id }, [
    'browser',
    'observer',
    'observation',
  ]),
  BrowserDecision: message('browser-decision', { browser: id, decision: id, abort: boolean }),
  SolverBrowserLost: message('browser-lost', { browser: id }),
  /**
   * One stderr log line of the runner, solver, workers or `verify-package`. Not a frame: it is
   * outside the `messages` table and its version is `v`, because stderr exists before `hello`.
   */
  ProcessLogLine: object(
    {
      v: { const: LOG_LINE_VERSION },
      t: {
        type: 'string',
        maxLength: 40,
        pattern: '^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:[.][0-9]{1,9})?(?:Z|[+-][0-9]{2}:[0-9]{2})$',
      },
      l: { enum: LOG_LEVELS },
      m: { type: 'string', maxLength: LOG_MESSAGE_MAX },
      ctx: {
        type: 'object',
        propertyNames: { enum: LOG_CONTEXT_KEYS },
        additionalProperties: { type: 'string', minLength: 1, maxLength: LOG_CONTEXT_VALUE_MAX },
      },
      tags: {
        type: 'object',
        maxProperties: LOG_TAGS_MAX,
        propertyNames: { pattern: LOG_KEY_PATTERN },
        additionalProperties: { type: 'string', maxLength: LOG_TAG_VALUE_MAX },
      },
    },
    ['v', 't', 'l', 'm'],
  ),
};

/**
 * Message catalogue by contract level and direction: `up` is what a process writes, `down` what
 * the backend writes to it. The backend validates every JSON header by its `t` against this table.
 */
const levelOneZero = {
  runner: {
    up: {
      hello: 'Hello',
      ready: 'Ready',
      heartbeat: 'Heartbeat',
      operation: 'OperationMessage',
      chunk: 'Chunk',
      'stream-end': 'StreamEnd',
      session: 'SessionMessage',
      intervention: 'InterventionMessage',
      reply: 'Reply',
      error: 'Failure',
      'need-solver': 'NeedSolver',
      'release-solver': 'ReleaseSolver',
      'open-browser': 'OpenBrowser',
      'browser-call': 'BrowserCall',
      'close-browser': 'CloseBrowser',
      'browser-decision': 'BrowserDecision',
    },
    down: {
      welcome: 'Welcome',
      submit: 'Submit',
      cancel: 'Cancel',
      pause: 'Pause',
      resume: 'Resume',
      request: 'Request',
      'solver-granted': 'SolverGranted',
      'solver-failed': 'SolverFailed',
      'browser-opened': 'BrowserOpened',
      'browser-result': 'BrowserResult',
      'browser-error': 'BrowserError',
      'browser-observation': 'BrowserObservation',
      'browser-closed': 'BrowserClosed',
    },
  },
  solver: {
    up: {
      hello: 'SolverHello',
      ready: 'Ready',
      heartbeat: 'Heartbeat',
      reply: 'SolverReply',
      error: 'Failure',
      'browser-observation': 'SolverObservation',
      'browser-lost': 'SolverBrowserLost',
    },
    down: {
      welcome: 'SolverWelcome',
      request: 'SolverRequest',
      'browser-decision': 'BrowserDecision',
    },
  },
} as const;

/**
 * Message catalogue by contract level and direction: `up` is what a process writes, `down` what
 * the backend writes to it. The backend validates every JSON header by its `t` against this table.
 */
export const messages = {
  [CONTRACT_LEVELS[0]]: levelOneZero,
  [CONTRACT_LEVELS[1]]: {
    ...levelOneZero,
    runner: {
      ...levelOneZero.runner,
      down: { ...levelOneZero.runner.down, 'cancel-intervention': 'CancelIntervention' },
    },
  },
} as const satisfies Record<string, Record<'runner' | 'solver', Record<'up' | 'down', Record<string, string>>>>;

export const schemas = Object.fromEntries(
  Object.keys(definitions).map((name) => [
    name,
    {
      $schema: 'https://json-schema.org/draft/2020-12/schema',
      $id: `https://manga-happiness.local/protocol/v${PROTOCOL_MAJOR}/${name}.json`,
      $ref: `#/$defs/${name}`,
      $defs: definitions,
    },
  ]),
) as Record<string, Schema>;

/** The properties of [value] without the session binding (`sessionId` and `generation`). */
function withoutSession<T extends Record<string, unknown>>(value: T): Omit<T, 'sessionId' | 'generation'> {
  return Object.fromEntries(Object.entries(value).filter(([key]) => key !== 'sessionId' && key !== 'generation')) as Omit<
    T,
    'sessionId' | 'generation'
  >;
}
