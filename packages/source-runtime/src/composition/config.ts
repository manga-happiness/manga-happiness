import { dirname, resolve, isAbsolute, join, relative } from 'node:path';
import { readFile, mkdtemp, realpath, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { assertJson, SourceError } from '@manga-happiness/extractor-sdk';
import type { JsonValue } from '@manga-happiness/extractor-sdk';
import type { StandaloneConfig } from './standalone-config.js';
import type { BrowserAdmission } from '../domain/models/browser/browser-admission.js';
import { SolverQueue } from '../domain/models/solver/solver-queue.js';
import type { OperationWait } from '../application/models/operation-wait.js';
import type { StandaloneContext } from './standalone-context.js';
import { PlaywrightBrowserController } from '../infrastructure/browser/playwright-browser-controller.js';
import { createStandaloneContext, networkKeyForProxy } from './standalone.js';
import { FlareSolverrClient } from '../infrastructure/solver/flare-solverr-client.js';
import { SiteCheckChain } from '../infrastructure/solver/site-check-chain.js';
import { SolverChain } from '../infrastructure/solver/solver-chain.js';
import { TrawlClient } from '../infrastructure/solver/trawl-client.js';
import { AtomicFileSessionStore } from '../infrastructure/sessions/atomic-file-session-store.js';
import type { EphemeralStandaloneContext } from './ephemeral-standalone-context.js';

type StandaloneSolver = NonNullable<StandaloneConfig['solvers']>[number];

const SERVICE_SCOPES: Readonly<Record<string, NonNullable<StandaloneSolver['scopes']>>> = {
  TRAWL: ['CHALLENGES', 'PAGES', 'SITE_CHECKS'],
  FLARESOLVERR: ['CHALLENGES', 'PAGES'],
};
const DEFAULT_TIMEOUT_MS = 60000;

const servicesOf = ({ service = 'FLARESOLVERR' }: StandaloneSolver) => SERVICE_SCOPES[service];

/** What [solver] is used for: what it says or, without it, everything its service does. */
const scopesOf = (solver: StandaloneSolver) => solver.scopes ?? servicesOf(solver) ?? [];

function validScopes(solver: StandaloneSolver): boolean {
  const offered = servicesOf(solver);
  const scopes: unknown = scopesOf(solver);

  return (
    offered !== undefined &&
    Array.isArray(scopes) &&
    scopes.length > 0 &&
    scopes.every((scope) => offered.includes(scope)) &&
    (scopes.includes('CHALLENGES') || !scopes.includes('PAGES'))
  );
}

export function parseStandaloneConfig(value: unknown): StandaloneConfig {
  assertJson(value);

  if (
    typeof value !== 'object' ||
    value === null ||
    Array.isArray(value) ||
    value.version !== 1 ||
    typeof value.sourceId !== 'string' ||
    !value.sourceId
  ) {
    throw new SourceError('INVALID_RESPONSE', 'Runtime config requires version 1 and sourceId');
  }

  const allowed = new Set([
    'version',
    'sourceId',
    'language',
    'accountId',
    'networkKey',
    'sessionId',
    'sessionDirectory',
    'identity',
    'initialCookies',
    'preferences',
    'requestsPerSecond',
    'maxConcurrent',
    'timeoutMs',
    'pollIntervalMs',
    'browser',
    'flareSolverr',
    'solvers',
    'pageDelivery',
  ]);

  for (const key of Object.keys(value)) {
    if (!allowed.has(key)) {
      throw new SourceError('INVALID_RESPONSE', `Unknown runtime setting: ${key}`);
    }
  }

  for (const key of ['requestsPerSecond', 'maxConcurrent', 'timeoutMs', 'pollIntervalMs']) {
    if (value[key] !== undefined && (typeof value[key] !== 'number' || value[key] <= 0 || !Number.isFinite(value[key]))) {
      throw new SourceError('INVALID_RESPONSE', `${key} must be positive`);
    }
  }

  for (const key of ['language', 'accountId', 'networkKey', 'sessionId', 'sessionDirectory']) {
    if (value[key] !== undefined && typeof value[key] !== 'string') {
      throw new SourceError('INVALID_RESPONSE', `${key} must be text`);
    }
  }

  if (value.networkKey !== undefined && !/^[A-Za-z0-9_.:-]{1,128}$/.test(String(value.networkKey))) {
    throw new SourceError('IDENTITY_CONFLICT', 'networkKey must be an opaque label, not a proxy URL or credential');
  }

  const config = structuredClone(value) as unknown as StandaloneConfig;

  for (const key of ['identity', 'preferences', 'browser', 'flareSolverr']) {
    const object = value[key];

    if (object !== undefined && (typeof object !== 'object' || object === null || Array.isArray(object))) {
      throw new SourceError('INVALID_RESPONSE', `${key} must be an object`);
    }
  }

  if (
    config.identity &&
    (typeof config.identity.userAgent !== 'string' ||
      !config.identity.userAgent.trim() ||
      !['fixed', 'allow-joint-update'].includes(config.identity.policy) ||
      (config.identity.proxy !== undefined && typeof config.identity.proxy !== 'string'))
  ) {
    throw new SourceError('IDENTITY_CONFLICT', 'Runtime identity must provide User-Agent and an explicit compatible policy');
  }

  for (const key of ['executablePath', 'profileDirectory', 'cdpEndpoint'] as const) {
    if (config.browser?.[key] !== undefined && typeof config.browser[key] !== 'string') {
      throw new SourceError('INVALID_RESPONSE', `browser.${key} must be text`);
    }
  }

  if (config.flareSolverr && typeof config.flareSolverr.endpoint !== 'string') {
    throw new SourceError('INVALID_RESPONSE', 'FlareSolverr endpoint is required');
  }

  if (
    config.solvers !== undefined &&
    (!Array.isArray(config.solvers) ||
      config.solvers.some(
        (solver) => typeof solver?.endpoint !== 'string' || (solver.name !== undefined && typeof solver.name !== 'string'),
      ))
  ) {
    throw new SourceError('INVALID_RESPONSE', 'solvers must be a list of endpoints, in the order to try them');
  }

  if (config.solvers && !config.solvers.every(validScopes)) {
    throw new SourceError(
      'INVALID_RESPONSE',
      'Every solver needs a known service and at least one of its scopes; PAGES also needs CHALLENGES',
    );
  }

  if (config.solvers && config.flareSolverr) {
    throw new SourceError('INVALID_RESPONSE', 'Use either flareSolverr or solvers, not both');
  }

  if (config.pageDelivery !== undefined && typeof config.pageDelivery !== 'boolean') {
    throw new SourceError('INVALID_RESPONSE', 'pageDelivery must be boolean');
  }

  if (
    config.initialCookies !== undefined &&
    (!Array.isArray(config.initialCookies) ||
      config.initialCookies.some((cookie) => typeof cookie?.url !== 'string' || typeof cookie?.cookie !== 'string'))
  ) {
    throw new SourceError('INVALID_RESPONSE', 'initialCookies must contain scoped URL/cookie strings');
  }

  if (config.browser?.headless !== undefined && typeof config.browser.headless !== 'boolean') {
    throw new SourceError('INVALID_RESPONSE', 'browser.headless must be boolean');
  }

  return config;
}

/** All filesystem paths in a config are relative to that file, not application globals. */
export async function createStandaloneContextFromFile(
  file: string,
  preferenceOverrides: Record<string, JsonValue> = {},
  runtimeOptions: {
    browserAdmission?: BrowserAdmission;
    solverQueue?: SolverQueue;
    waitOf?: (operationId: string) => OperationWait | undefined;
  } = {},
): Promise<StandaloneContext> {
  const path = resolve(file);
  let value: unknown;

  try {
    value = JSON.parse(await readFile(path, 'utf8'));
  } catch {
    throw new SourceError('INVALID_RESPONSE', 'Runtime configuration could not be read as JSON');
  }

  const config = parseStandaloneConfig(value);
  const base = dirname(path);
  const browser = new PlaywrightBrowserController({
    ...config.browser,
    ...(config.browser?.profileDirectory ? { profileDirectory: resolve(base, config.browser.profileDirectory) } : {}),
    ...(config.browser?.executablePath ? { executablePath: resolve(base, config.browser.executablePath) } : {}),
  });
  const networkKey = config.networkKey ?? networkKeyForProxy(config.identity?.proxy);
  const configured: StandaloneSolver[] = config.solvers ?? (config.flareSolverr ? [{ name: 'FlareSolverr', ...config.flareSolverr }] : []);
  const solvers = configured.map((solver, index) => ({
    ...solver,
    scopes: scopesOf(solver),
    reference: { id: `solver-${index + 1}`, name: solver.name ?? new URL(solver.endpoint).host },
  }));
  const challengeSolvers = solvers.filter(({ scopes }) => scopes.includes('CHALLENGES'));
  const checkSolvers = solvers.filter(({ scopes }) => scopes.includes('SITE_CHECKS'));
  const solverQueue = runtimeOptions.solverQueue ?? new SolverQueue();
  const context = await createStandaloneContext({
    sourceId: config.sourceId,
    ...(config.language ? { language: config.language } : {}),
    ...(config.accountId ? { accountId: config.accountId } : {}),
    networkKey,
    ...(config.sessionId ? { sessionId: config.sessionId } : {}),
    ...(config.identity ? { identity: config.identity } : {}),
    ...(config.sessionDirectory ? { store: new AtomicFileSessionStore(resolve(base, config.sessionDirectory)) } : {}),
    preferences: { ...config.preferences, ...preferenceOverrides },
    browser,
    ...(runtimeOptions.browserAdmission ? { browserAdmission: runtimeOptions.browserAdmission } : {}),
    ...(challengeSolvers.length
      ? {
          solver: new SolverChain(
            challengeSolvers.map(({ reference, scopes, endpoint, timeoutMs, ...solver }) => ({
              solver: reference,
              client: new FlareSolverrClient({
                endpoint,
                networkKey: solver.networkKey ?? networkKey,
                ...(timeoutMs !== undefined ? { timeoutMs } : {}),
              }),
              pages: scopes.includes('PAGES'),
            })),
          ),
        }
      : {}),
    ...(checkSolvers.length
      ? {
          siteChecks: new SiteCheckChain(
            checkSolvers.map(({ reference, endpoint, timeoutMs = DEFAULT_TIMEOUT_MS }) => ({
              solver: reference,
              client: new TrawlClient({ endpoint }),
              timeoutMs,
            })),
            solverQueue,
          ),
        }
      : {}),
    ...(config.pageDelivery ? { pageDelivery: () => true } : {}),
    solverQueue,
    ...(runtimeOptions.waitOf ? { waitOf: runtimeOptions.waitOf } : {}),
    ...(config.requestsPerSecond !== undefined ? { requestsPerSecond: config.requestsPerSecond } : {}),
    ...(config.maxConcurrent !== undefined ? { maxConcurrent: config.maxConcurrent } : {}),
    ...(config.timeoutMs !== undefined ? { timeoutMs: config.timeoutMs } : {}),
    ...(config.pollIntervalMs !== undefined ? { pollIntervalMs: config.pollIntervalMs } : {}),
  });

  if (config.initialCookies?.length && context.session.generation === 1 && context.session.revision === 0) {
    await context.session.installConfiguration(context.session.identity, config.initialCookies, {
      preserveCookies: true,
      advanceGeneration: false,
    });
  }

  const close = context.close;

  return {
    ...context,
    async close() {
      try {
        await close();
      } finally {
        await browser.close();
      }
    },
  };
}

/** A smoke owns this isolated directory; persistent user sessions are never imported. */
export async function createEphemeralStandaloneContextFromFile(
  file: string,
  preferenceOverrides: Record<string, JsonValue> = {},
): Promise<EphemeralStandaloneContext> {
  const sourcePath = resolve(file);
  let input: unknown;

  try {
    input = JSON.parse(await readFile(sourcePath, 'utf8'));
  } catch {
    throw new SourceError('INVALID_RESPONSE', 'Runtime configuration could not be read as JSON');
  }

  const config = parseStandaloneConfig(input);
  const parent = await realpath(tmpdir());
  const directory = await mkdtemp(join(parent, 'manga-happiness-smoke-'));
  const removeOwnedDirectory = async () => {
    const target = await realpath(directory);
    const child = relative(parent, target);

    if (isAbsolute(child) || !/^manga-happiness-smoke-[A-Za-z0-9]+$/.test(child)) {
      throw new Error('Refusing to remove an unowned smoke directory');
    }

    await rm(target, { recursive: true, force: true, maxRetries: 10, retryDelay: 100 });
  };
  let context: StandaloneContext;

  try {
    delete config.sessionId;
    config.sessionDirectory = join(directory, 'sessions');
    config.browser = {
      ...config.browser,
      profileDirectory: join(directory, 'profiles'),
      ...(config.browser?.executablePath ? { executablePath: resolve(dirname(sourcePath), config.browser.executablePath) } : {}),
    };
    const isolatedFile = join(directory, 'runtime.json');

    await writeFile(isolatedFile, JSON.stringify(config), { mode: 0o600 });
    context = await createStandaloneContextFromFile(isolatedFile, preferenceOverrides);
  } catch (error) {
    await removeOwnedDirectory();

    throw error;
  }

  let closed = false;
  let closing: Promise<void> | undefined;
  const assertOpen = () => {
    if (closed) {
      throw new SourceError('CANCELLED', 'Smoke session is closed');
    }
  };

  return {
    ...context,
    ephemeral: true,
    temporaryDirectory: directory,
    http: {
      async request(request) {
        assertOpen();
        const response = await context.http.request(request);

        if (closed) {
          await response.body?.cancel();

          throw new SourceError('CANCELLED', 'Smoke session closed during request');
        }

        return response;
      },
    },
    ...(context.browser
      ? {
          browser: {
            resolve: (request) => {
              assertOpen();

              return context.browser!.resolve(request);
            },
            getResult: async <T extends JsonValue>(operationId: string, reference: import('@manga-happiness/extractor-sdk').JsonObject) => {
              assertOpen();

              return context.browser!.getResult?.<T>(operationId, reference);
            },
            ...(context.browser.run
              ? {
                  run: <T extends JsonValue>(task: import('@manga-happiness/extractor-sdk').BrowserTask<T>) => {
                    assertOpen();

                    return context.browser!.run!<T>(task);
                  },
                }
              : {}),
          },
        }
      : {}),
    ...(context.recovery
      ? {
          recovery: {
            recover: (error, operation, options) => {
              assertOpen();

              return context.recovery!.recover(error, operation, options);
            },
          },
        }
      : {}),
    close() {
      if (!closing) {
        closed = true;
        closing = (async () => {
          try {
            await context.close();
          } finally {
            try {
              await context.session.installConfiguration(context.session.identity, [], {
                preserveCookies: false,
                advanceGeneration: true,
              });
            } finally {
              await removeOwnedDirectory();
            }
          }
        })();
      }

      return closing;
    },
  };
}
