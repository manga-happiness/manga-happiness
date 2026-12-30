import {
  CHUNK_MAX_BYTES,
  CONTRACT_LEVELS,
  EVALUATE_FAILURES,
  EVALUATE_SCRIPT_MAX_BYTES,
  INTERVENTION_END_REASONS,
  LOG_CONTEXT_KEYS,
  LOG_CONTEXT_VALUE_MAX,
  LOG_KEY_PATTERN,
  LOG_LEVELS,
  LOG_LINE_VERSION,
  LOG_MESSAGE_MAX,
  LOG_TAG_VALUE_MAX,
  LOG_TAGS_MAX,
  METHOD_LEVELS,
  METHODS,
  OPERATION_STATES,
  PAGE_FORM_MAX_LENGTH,
  PROTOCOL_MAJOR,
  REQUEST_KINDS,
  SITE_CHECK_SERVICES,
  SITE_CHECKS,
  SOLVER_REQUEST_KINDS,
  USER_AGENT_ORIGINS,
  WAIT_CLASSES,
} from './types.js';

type Schema = Record<string, unknown>;

/**
 * Whether the definitions being built are those of level 1.2 or later. Levels 1.0 and 1.1 keep the
 * schemas they always had, byte for byte; a type that changes at 1.2 gets a schema of its own, named
 * with the `12` suffix, and only `messages['1.2']` and later point to it.
 */
type Next = boolean;

/** The name of [name]'s schema at the level being built: suffixed with `12` from level 1.2. */
const named = (name: string, next: Next) => (next ? `${name}12` : name);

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
/** Since level 1.2 a chapter may carry the address of its thumbnail. */
const chapterSchema = (next: Next) =>
  object(
    {
      ...reference,
      mangaId: text,
      name: { type: 'string' },
      number: text,
      scanlator: { type: 'string' },
      uploadedAt: text,
      commentsUrl: url,
      ...(next ? { thumbnailUrl: url } : {}),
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
const localWork = (next: Next) => object({ key: text, manga: ref('Manga'), chapters: list(ref(named('Chapter', next))) });
/** Tachiyomi/Mihon source ID: the canonical decimal of a signed 64-bit integer. */
const upstreamSourceId = { type: 'string', maxLength: 20, pattern: '^(0|-?[1-9][0-9]{0,18})$' };

/**
 * Input of `upstream-identity`. Since level 4.1 `toLocal` may carry the backup's `upstreamSourceId`, the
 * Tachiyomi/Mihon ID of the works it converts, so a source can read the URL layout of that ID.
 */
function upstreamIdentityInput(next: Next): Schema {
  return {
    oneOf: ['toLocal', 'toUpstream'].map((direction) =>
      object(
        {
          mode: upstreamIdentityMode,
          direction: { const: direction },
          ...(direction === 'toLocal' ? { upstreamSourceId } : {}),
          works: list(direction === 'toLocal' ? upstreamWork : localWork(next), 500),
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
const inputs = (next: Next): Record<string, Schema> => ({
  getSearchManga: object({ page: positive, query: { type: 'string', maxLength: 4096 }, filters: metadata }, ['page']),
  getPopularManga: object({ page: positive }),
  getLatestUpdates: object({ page: positive }),
  getMangaUpdate: object(
    {
      manga: ref('Manga'),
      chapters: list(ref(named('Chapter', next))),
      fetchDetails: boolean,
      fetchChapters: boolean,
    },
    ['manga', 'fetchDetails', 'fetchChapters'],
  ),
  getPageList: object({ chapter: ref(named('Chapter', next)) }),
  getImage: object({ page: ref('Page') }),
  getCover: object({ manga: ref('Manga') }),
  getFilters: object({}),
  getPreferences: object({}),
  ...(next ? { getChapterThumbnail: object({ chapter: ref('Chapter12') }) } : {}),
});
const requiredCommand = ['operationId', 'sourceId', 'sourceRevision', 'method', 'input', 'wait'];
/** Methods of the level being built, without `upstream-identity`, whose schemas differ. */
const regularMethods = (next: Next) =>
  METHODS.filter((method) => method !== 'upstream-identity' && (next || METHOD_LEVELS[method] === undefined));
const sessionlessCommand = withoutSession(commandBase);
const error = object(
  {
    code: { ...text, maxLength: 128, pattern: '^[A-Z_]+$' },
    message: { ...text, maxLength: 256 },
    retryable: boolean,
    httpStatus: { type: 'integer', minimum: 100, maximum: 599 },
    /**
     * For `SERVER_BLOCKED`, when the source's pause of verifications ends; for `SOURCE_LIMITED`, when the site accepts
     * the action again (epoch milliseconds).
     */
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
function operationSchema(includeResult: boolean, next: Next = false): Schema {
  const result = includeResult ? { result: ref('Json') } : {};
  const identity = {
    method: { const: 'upstream-identity' },
    state: { enum: ['RUNNING', 'WAITING_FOR_HUMAN', 'SUCCEEDED', 'FAILED', 'CANCELLED', 'EXPIRED'] },
    ...(includeResult ? { result: upstreamIdentityResult } : {}),
  };

  return {
    oneOf: [
      object({ ...operationProperties, ...result, method: { enum: regularMethods(next) } }, operationRequired),
      object({ ...operationProperties, ...identity }, operationRequired),
      object(
        { ...sessionlessOperation, ...identity, state: { enum: ['RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED', 'EXPIRED'] } },
        requireNoSession,
      ),
    ],
  };
}

/** Since level 1.4: a challenge solver of the backend's list, never with its address. */
const solverReference = object({ id, name: { ...text, maxLength: 80 } });
const sessionSchema = (added: Record<string, Schema> = {}) =>
  object(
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
      ...added,
    },
    ['id', 'sourceId', 'generation', 'revision', 'status'],
  );
/** Reasons a verification could end for before level 1.4, which adds `PAGES_DELIVERED`. */
const endReasonsUntilOneThree = INTERVENTION_END_REASONS.filter((reason) => reason !== 'PAGES_DELIVERED');
const interventionSchema = (endReasons: readonly string[]) =>
  object(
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
        enum: [
          'AUTO_SOLVING',
          'WAITING_FOR_BROWSER',
          'WAITING_FOR_HUMAN',
          'VALIDATING',
          'RESOLVED',
          'EXPIRED',
          'CANCELLED',
          'BROWSER_LOST',
        ],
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
      endReason: { enum: [...endReasons] },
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
/** Since level 1.2 a source may declare `browserAutomation`, optional like `upstreamIdentity`. */
const capabilitiesSchema = (next: Next) =>
  object(
    { ...booleanCapabilities, upstreamIdentity: upstreamIdentityMode, ...(next ? { browserAutomation: boolean } : {}) },
    Object.keys(booleanCapabilities),
  );
const capabilities = capabilitiesSchema(false);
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
const revisionLoadOf = (next: Next) => ({
  operationId: id,
  sourceId,
  revision: sourceRevision,
  hash,
  packageVersion: positive,
  manifest: ref(named('PackageManifest', next)),
});
const runnerSettingsSchema = (added: Record<string, Schema> = {}) =>
  object(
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
      ...added,
    },
    ['workers', 'heartbeatMs', 'maxChunkBytes'],
  );
const runnerSettings = runnerSettingsSchema();
const solverSettings = object(
  {
    flareSolverrUrl: url,
    flareSolverrTimeoutMs: { type: 'integer', minimum: 1000, maximum: 600000 },
  },
  ['flareSolverrTimeoutMs'],
);
/** Since level 1.2 a page also evaluates a source script (`evaluate`); [more] are the actions a later level adds. */
const browserCallSchema = (next: Next, more: Schema[] = []) => ({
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
    ...(next
      ? [
          /**
           * A function expression the page's main world calls with `argument`; its JSON result answers.
           * `timeoutMs` is what is left of the task or verification that asks.
           */
          object(
            {
              action: { const: 'evaluate' },
              script: { type: 'string', minLength: 1, maxLength: EVALUATE_SCRIPT_MAX_BYTES },
              argument: ref('Json'),
              timeoutMs: { type: 'integer', minimum: 1, maximum: 3600000 },
            },
            ['action', 'script', 'timeoutMs'],
          ),
        ]
      : []),
    ...more,
  ],
});
const browserCall = browserCallSchema(false);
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
/**
 * Since level 1.2: the browser of an automatic task of a source. Nobody drives it, so it has no
 * intervention, display or remote desktop.
 */
const automaticBrowserSession = {
  browser: id,
  sourceId,
  sessionId: id,
  sessionGeneration: positive,
  url,
  identity: solverIdentity,
  human: { const: false },
  timeoutMs: { type: 'integer', minimum: 1000, maximum: 3600000 },
  seed: delivery,
};
const automaticBrowserSessionRequired = Object.keys(automaticBrowserSession).filter((key) => key !== 'seed');

const repliesOf = (next: Next, sessionName = 'Session', settings = runnerSettings): Record<(typeof REQUEST_KINDS)[number], Schema> => ({
  preferences: ref('Preferences'),
  'save-preferences': ref('Preferences'),
  'configure-session': ref(sessionName),
  'retry-session': ref(sessionName),
  'retry-source': ref(sessionName),
  'load-revision': object({ sourceId, revision: sourceRevision, source: ref(named('Source', next)) }),
  'revoke-revision': object({ sourceId, revision: sourceRevision }),
  usage: object({ revisions: list(object({ sourceId, sourceRevision, activeLeases: uint, draining: boolean })) }),
  configure: settings,
  'configure-network': object({}),
});
const replies = repliesOf(false);

const solverRepliesOf = (next: Next): Record<Exclude<(typeof SOLVER_REQUEST_KINDS)[number], 'deliver-page'>, Schema> => ({
  /** `challenge`: whether FlareSolverr met a challenge, which its solution shows with `cf_clearance`. */
  solve: object({ userAgent: { ...text, maxLength: 1024 }, delivery, challenge: boolean }, ['userAgent', 'delivery']),
  'open-browser': object({ browser: id, vnc: boolean }),
  'close-browser': object({ browser: id, delivery: { anyOf: [delivery, { type: 'null' }] } }),
  /** Since level 1.2 `evaluate` answers with its `value`, or why it failed. */
  browser: object(
    {
      urls: list(text, 2000),
      delivery,
      challenge: boolean,
      ...(next ? { value: ref('Json'), failure: { enum: [...EVALUATE_FAILURES] } } : {}),
    },
    [],
  ),
  /** FlareSolverr's own User-Agent, or the challenge browser's when FlareSolverr is not configured or not reachable. */
  'user-agent': object({ userAgent: { ...text, maxLength: 1024 }, origin: { enum: ['flaresolverr', 'browser'] } }),
});
const solverReplies = solverRepliesOf(false);

/** Manifest of a revision to load. Since level 4.1 it may declare `acceptedUpstreamSourceIds`. */
function packageManifest(next: Next = false): Schema {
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
      capabilities: capabilitiesSchema(next),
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
function submit(next: Next = false): Schema {
  const input = inputs(next);

  return {
    oneOf: [
      ...regularMethods(next).map((method) =>
        message('submit', { ...commandBase, method: { const: method }, input: input[method]! }, requiredCommand),
      ),
      ...['offline', 'online'].map((mode) =>
        message(
          'submit',
          {
            ...(mode === 'offline' ? sessionlessCommand : commandBase),
            method: { const: 'upstream-identity' },
            input: { ...upstreamIdentityInput(next), type: 'object', properties: { mode: { const: mode } } },
          },
          requiredCommand,
        ),
      ),
    ],
  };
}

/** Backend requests to the runner; level 4.1 loads manifests that declare accepted upstream source IDs. */
function request(next: Next = false, settingsName = 'RunnerSettings'): Schema {
  const revisionLoad = revisionLoadOf(next);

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
      message('request', { rid, of: { const: 'configure' }, settings: ref(settingsName) }),
      message('request', {
        rid,
        of: { const: 'configure-network' },
        routes: list(object({ sourceId, routeId: id, proxy }, ['sourceId', 'routeId'])),
      }),
    ],
  };
}

/** An automatic resolution the runner asks for; [added] are the fields a later level adds. */
function needSolver(added: Record<string, Schema> = {}): Schema {
  return message(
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
      ...added,
    },
    ['request', 'sourceId', 'sessionId', 'sessionGeneration', 'interventionId', 'url', 'identity', 'wait'],
  );
}

/** Definitions of levels 1.0 and 1.1. */
const baseDefinitions: Record<string, Schema> = {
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
  Chapter: chapterSchema(false),
  Page: page,
  Error: error,
  Source: object({ id: sourceId, name: text, language: text, version: text, capabilities, sourceRevision }),
  Preferences: object({ sourceId, values: metadata, definitions: list(metadata, 1000) }),
  Session: sessionSchema(),
  Intervention: interventionSchema(endReasonsUntilOneThree),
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
  NeedSolver: needSolver(),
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

/** Since level 1.3: the language tag (BCP 47) of the source whose browser opens. */
const browserLanguage = { type: 'string', maxLength: 35, pattern: '^[A-Za-z]{2,3}(?:-[A-Za-z0-9]{1,8})*$' };
/** What the runner asks the backend from level 1.2; [added] are the fields a later level adds to every browser. */
const openBrowser = (added: Record<string, Schema> = {}, more: Schema[] = []): Schema => ({
  oneOf: [
    message('open-browser', { ...browserSession, ...added }, browserSessionRequired),
    message(
      'open-browser',
      {
        ...automaticBrowserSession,
        ...added,
        wait: { enum: WAIT_CLASSES },
        /** Epoch milliseconds after which an interactive wait no longer accepts a slot. */
        deadline: uint,
      },
      [...automaticBrowserSessionRequired, 'wait'],
    ),
    ...more,
  ],
});
/**
 * What the backend asks a solver process from level 1.2; [added] as in [openBrowser], [solve] the same for `solve`, [calls]
 * the page actions a later level adds and [more] its other requests.
 */
const solverRequest = (
  added: Record<string, Schema> = {},
  solve: Record<string, Schema> = {},
  more: Schema[] = [],
  calls: Schema[] = [],
): Schema => ({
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
        ...solve,
      },
      ['rid', 'of', 'sourceId', 'url', 'identity', 'timeoutMs', ...Object.keys(solve)],
    ),
    message('request', { rid, of: { const: 'open-browser' }, ...browserSession, ...added }, ['rid', 'of', ...browserSessionRequired]),
    message('request', { rid, of: { const: 'open-browser' }, ...automaticBrowserSession, ...added }, [
      'rid',
      'of',
      ...automaticBrowserSessionRequired,
    ]),
    message('request', { rid, of: { const: 'close-browser' }, browser: id, collectCookies: boolean }),
    message('request', { rid, of: { const: 'browser' }, browser: id, request: browserCallSchema(true, calls) }),
    message('request', { rid, of: { const: 'user-agent' } }),
    ...more,
  ],
});

/** Definitions that level 1.2 adds: the new schemas of the types it changes. */
const levelOneTwoDefinitions: Record<string, Schema> = {
  PackageManifest12: packageManifest(true),
  Chapter12: chapterSchema(true),
  Source12: object({ id: sourceId, name: text, language: text, version: text, capabilities: capabilitiesSchema(true), sourceRevision }),
  Operation12: operationSchema(true, true),
  OperationMessage12: message('operation', { operation: ref('Operation12') }),
  Reply12: {
    oneOf: Object.entries(repliesOf(true)).map(([kind, data]) => message('reply', { rid, of: { const: kind }, data })),
  },
  /** An intervention browser as before, or the browser of an automatic task, which waits for its slot by `wait`. */
  OpenBrowser12: openBrowser(),
  BrowserCall12: message('browser-call', { call: id, browser: id, request: browserCallSchema(true) }),
  Submit12: submit(true),
  Request12: request(true),
  BrowserResult12: message('browser-result', { call: id, result: solverRepliesOf(true).browser }),
  /** `error` says why an automatic browser never opened: no slot in time (`CHALLENGE_SOLVER_TIMEOUT`) or no solver. */
  BrowserClosed12: message(
    'browser-closed',
    { browser: id, delivery: { anyOf: [delivery, { type: 'null' }] }, lost: boolean, error: ref('Error') },
    ['browser', 'delivery', 'lost'],
  ),
  SolverRequest12: solverRequest(),
  SolverReply12: {
    oneOf: Object.entries(solverRepliesOf(true)).map(([kind, data]) => message('reply', { rid, of: { const: kind }, data })),
  },
};

/** Definitions that level 1.3 adds: browsers open in the language of their source. */
const levelOneThreeDefinitions: Record<string, Schema> = {
  OpenBrowser13: openBrowser({ language: browserLanguage }),
  SolverRequest13: solverRequest({ language: browserLanguage }),
};

/** The request of a page a solver delivers: a `GET`, or a `POST` of a form. */
const pageRequests: { properties: Record<string, Schema>; required: string[] }[] = [
  { properties: { url, method: { const: 'GET' } }, required: ['url', 'method'] },
  {
    properties: { url, method: { const: 'POST' }, form: { type: 'string', minLength: 1, maxLength: PAGE_FORM_MAX_LENGTH } },
    required: ['url', 'method', 'form'],
  },
];
/** Addresses never travel to the runner: only a request to a solver process names one. */
const solverEndpoint = { ...url, maxLength: 2048 };
/** One-use delivery files of a delivered page: its content and its cookies. */
const deliveredPage = { page: delivery, delivery };

/** What the backend asks the solver process for a delivered page. */
const deliverPageRequests = pageRequests.map(({ properties, required }) =>
  message(
    'request',
    {
      rid,
      of: { const: 'deliver-page' },
      sourceId,
      ...properties,
      identity: solverIdentity,
      timeoutMs: { type: 'integer', minimum: 1000, maximum: 600000 },
      seed: delivery,
      endpoint: solverEndpoint,
    },
    ['rid', 'of', 'sourceId', ...required, 'identity', 'timeoutMs', 'endpoint'],
  ),
);

/** Definitions that level 1.4 adds: several challenge solvers, and pages delivered by one of them. */
const levelOneFourDefinitions: Record<string, Schema> = {
  Session14: sessionSchema({
    userAgentOrigin: { enum: [...USER_AGENT_ORIGINS] },
    /** The solver that delivers the source's pages while the site refuses the server, until `until` (epoch milliseconds). */
    pageDelivery: object({ solver: solverReference, until: uint }),
  }),
  Intervention14: interventionSchema(INTERVENTION_END_REASONS),
  /** `pageDeliverySources`: the sources whose pages a solver may deliver when their site refuses the server. */
  RunnerSettings14: runnerSettingsSchema({ pageDeliverySources: list(sourceId) }),
  SessionMessage14: message('session', { session: ref('Session14') }),
  InterventionMessage14: message('intervention', { intervention: ref('Intervention14') }),
  Reply14: {
    oneOf: Object.entries(repliesOf(true, 'Session14', ref('RunnerSettings14'))).map(([kind, data]) =>
      message('reply', { rid, of: { const: kind }, data }),
    ),
  },
  /** `exclude`: the solvers this verification already tried. */
  NeedSolver14: needSolver({ exclude: list(id, 64) }),
  /** A page the solver `solver` requests for the source, in the same queue; `release-solver` cancels it. */
  NeedPage14: {
    oneOf: pageRequests.map(({ properties, required }) =>
      message(
        'need-page',
        {
          request: id,
          sourceId,
          sessionId: id,
          sessionGeneration: positive,
          ...properties,
          identity: solverIdentity,
          solver: id,
          wait: { enum: WAIT_CLASSES },
          deadline: uint,
          seed: delivery,
        },
        ['request', 'sourceId', 'sessionId', 'sessionGeneration', ...required, 'identity', 'solver', 'wait'],
      ),
    ),
  },
  Welcome14: message('welcome', { level, generation: positive, packagesRoot: text, settings: ref('RunnerSettings14') }),
  Request14: request(true, 'RunnerSettings14'),
  SolverGranted14: message(
    'solver-granted',
    { request: id, userAgent: { ...text, maxLength: 1024 }, delivery, challenge: boolean, solver: solverReference },
    ['request', 'userAgent', 'delivery', 'solver'],
  ),
  /** `solver` is the one that failed; without it no solver was left to try. */
  SolverFailed14: message('solver-failed', { request: id, error: ref('Error'), solver: solverReference }, ['request', 'error']),
  PageReady14: message('page-ready', { request: id, ...deliveredPage }),
  /** Every request names its own solver, so the handshake carries no settings. */
  SolverWelcome14: message('welcome', { level }),
  SolverRequest14: solverRequest({ language: browserLanguage }, { endpoint: solverEndpoint }, deliverPageRequests),
  SolverReply14: {
    oneOf: Object.entries({ ...solverRepliesOf(true), 'deliver-page': object(deliveredPage) }).map(([kind, data]) =>
      message('reply', { rid, of: { const: kind }, data }),
    ),
  },
};

/** Passes the check the open page shows. `timeoutMs` is what is left of the verification that asks. */
const passCheck = object({
  action: { const: 'pass' },
  check: { enum: [...SITE_CHECKS] },
  timeoutMs: { type: 'integer', minimum: 1, maximum: 3600000 },
});
/** What a page call answers from level 1.5: `passed` answers `pass`. */
const browserAnswer = object(
  { ...(solverRepliesOf(true).browser as { properties: Record<string, Schema> }).properties, passed: boolean },
  [],
);

/** Definitions that level 1.5 adds: automatic browsers of a challenge solver, in which a source passes a check of its site. */
const levelOneFiveDefinitions: Record<string, Schema> = {
  OpenBrowser15: openBrowser({ language: browserLanguage }, [
    message(
      'open-browser',
      {
        ...automaticBrowserSession,
        language: browserLanguage,
        siteCheck: { const: true },
        /** The solvers this verification already tried. */
        exclude: list(id, 64),
        wait: { enum: WAIT_CLASSES },
        deadline: uint,
      },
      [...automaticBrowserSessionRequired, 'siteCheck', 'exclude', 'wait'],
    ),
  ]),
  BrowserCall15: message('browser-call', { call: id, browser: id, request: browserCallSchema(true, [passCheck]) }),
  BrowserOpened15: message('browser-opened', { browser: id, solver: solverReference, userAgent: { ...text, maxLength: 1024 } }, [
    'browser',
  ]),
  BrowserResult15: message('browser-result', { call: id, result: browserAnswer }),
  /** `solver` is the one that failed in a site check; without it no solver was left to try. */
  BrowserClosed15: message(
    'browser-closed',
    { browser: id, delivery: { anyOf: [delivery, { type: 'null' }] }, lost: boolean, error: ref('Error'), solver: solverReference },
    ['browser', 'delivery', 'lost'],
  ),
  SolverRequest15: solverRequest(
    { language: browserLanguage },
    { endpoint: solverEndpoint },
    [
      ...deliverPageRequests,
      message(
        'request',
        {
          rid,
          of: { const: 'open-browser' },
          ...automaticBrowserSession,
          language: browserLanguage,
          service: { enum: [...SITE_CHECK_SERVICES] },
          endpoint: solverEndpoint,
        },
        ['rid', 'of', ...automaticBrowserSessionRequired, 'service', 'endpoint'],
      ),
    ],
    [passCheck],
  ),
  /** The browser of a site check answers with the User-Agent it presents. */
  SolverReply15: {
    oneOf: Object.entries({
      ...solverRepliesOf(true),
      browser: browserAnswer,
      'open-browser': object({ browser: id, vnc: boolean, userAgent: { ...text, maxLength: 1024 } }, ['browser', 'vnc']),
      'deliver-page': object(deliveredPage),
    }).map(([kind, data]) => message('reply', { rid, of: { const: kind }, data })),
  },
};

const definitionsUntilOneTwo: Record<string, Schema> = { ...baseDefinitions, ...levelOneTwoDefinitions };
const definitionsUntilOneThree: Record<string, Schema> = { ...definitionsUntilOneTwo, ...levelOneThreeDefinitions };
const definitionsUntilOneFour: Record<string, Schema> = { ...definitionsUntilOneThree, ...levelOneFourDefinitions };

/** Every definition of every level, by schema name. */
export const definitions: Record<string, Schema> = { ...definitionsUntilOneFour, ...levelOneFiveDefinitions };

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
const levelOneOne = {
  ...levelOneZero,
  runner: {
    ...levelOneZero.runner,
    down: { ...levelOneZero.runner.down, 'cancel-intervention': 'CancelIntervention' },
  },
} as const;

/** Level 1.2: chapter thumbnails, automatic browser tasks, `evaluate` and the `browserAutomation` capability. */
const levelOneTwo = {
  runner: {
    up: {
      ...levelOneOne.runner.up,
      operation: 'OperationMessage12',
      reply: 'Reply12',
      'open-browser': 'OpenBrowser12',
      'browser-call': 'BrowserCall12',
    },
    down: {
      ...levelOneOne.runner.down,
      submit: 'Submit12',
      request: 'Request12',
      'browser-result': 'BrowserResult12',
      'browser-closed': 'BrowserClosed12',
    },
  },
  solver: {
    up: { ...levelOneOne.solver.up, reply: 'SolverReply12' },
    down: { ...levelOneOne.solver.down, request: 'SolverRequest12' },
  },
} as const;

/** Level 1.3: the language a browser opens in. */
const levelOneThree = {
  runner: {
    ...levelOneTwo.runner,
    up: { ...levelOneTwo.runner.up, 'open-browser': 'OpenBrowser13' },
  },
  solver: {
    ...levelOneTwo.solver,
    down: { ...levelOneTwo.solver.down, request: 'SolverRequest13' },
  },
} as const;

/** Level 1.4: several challenge solvers tried in order, and pages delivered by one of them. */
const levelOneFour = {
  runner: {
    up: {
      ...levelOneThree.runner.up,
      session: 'SessionMessage14',
      intervention: 'InterventionMessage14',
      reply: 'Reply14',
      'need-solver': 'NeedSolver14',
      'need-page': 'NeedPage14',
    },
    down: {
      ...levelOneThree.runner.down,
      welcome: 'Welcome14',
      request: 'Request14',
      'solver-granted': 'SolverGranted14',
      'solver-failed': 'SolverFailed14',
      'page-ready': 'PageReady14',
    },
  },
  solver: {
    up: { ...levelOneThree.solver.up, reply: 'SolverReply14' },
    down: { ...levelOneThree.solver.down, welcome: 'SolverWelcome14', request: 'SolverRequest14' },
  },
} as const;

/** Level 1.5: checks of a site passed in an automatic browser of a challenge solver. */
const levelOneFive = {
  runner: {
    up: { ...levelOneFour.runner.up, 'open-browser': 'OpenBrowser15', 'browser-call': 'BrowserCall15' },
    down: {
      ...levelOneFour.runner.down,
      'browser-opened': 'BrowserOpened15',
      'browser-result': 'BrowserResult15',
      'browser-closed': 'BrowserClosed15',
    },
  },
  solver: {
    up: { ...levelOneFour.solver.up, reply: 'SolverReply15' },
    down: { ...levelOneFour.solver.down, request: 'SolverRequest15' },
  },
} as const;

/**
 * Message catalogue by contract level and direction: `up` is what a process writes, `down` what
 * the backend writes to it. The backend validates every JSON header by its `t` against this table.
 */
export const messages = {
  [CONTRACT_LEVELS[0]]: levelOneZero,
  [CONTRACT_LEVELS[1]]: levelOneOne,
  [CONTRACT_LEVELS[2]]: levelOneTwo,
  [CONTRACT_LEVELS[3]]: levelOneThree,
  [CONTRACT_LEVELS[4]]: levelOneFour,
  [CONTRACT_LEVELS[5]]: levelOneFive,
} as const satisfies Record<string, Record<'runner' | 'solver', Record<'up' | 'down', Record<string, string>>>>;

/**
 * One self-contained document per schema. It embeds only the definitions of the level that added it
 * and of earlier ones, so adding a level never changes its bytes.
 */
const document = (name: string, defs: Record<string, Schema>): Schema => ({
  $schema: 'https://json-schema.org/draft/2020-12/schema',
  $id: `https://manga-happiness.local/protocol/v${PROTOCOL_MAJOR}/${name}.json`,
  $ref: `#/$defs/${name}`,
  $defs: defs,
});

export const schemas = Object.fromEntries([
  ...Object.keys(baseDefinitions).map((name) => [name, document(name, baseDefinitions)]),
  ...Object.keys(levelOneTwoDefinitions).map((name) => [name, document(name, definitionsUntilOneTwo)]),
  ...Object.keys(levelOneThreeDefinitions).map((name) => [name, document(name, definitionsUntilOneThree)]),
  ...Object.keys(levelOneFourDefinitions).map((name) => [name, document(name, definitionsUntilOneFour)]),
  ...Object.keys(levelOneFiveDefinitions).map((name) => [name, document(name, definitions)]),
]) as Record<string, Schema>;

/** The properties of [value] without the session binding (`sessionId` and `generation`). */
function withoutSession<T extends Record<string, unknown>>(value: T): Omit<T, 'sessionId' | 'generation'> {
  return Object.fromEntries(Object.entries(value).filter(([key]) => key !== 'sessionId' && key !== 'generation')) as Omit<
    T,
    'sessionId' | 'generation'
  >;
}
