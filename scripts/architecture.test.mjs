import assert from 'node:assert/strict';
import { resolve } from 'node:path';
import test from 'node:test';
import ts from 'typescript';
import {
  dependencyViolations,
  distributionBoundaryViolations,
  fileNamingViolations,
  importViolation,
  isTypeOnlyDeclaration,
  layerPlacementViolation,
  layerViolation,
  offlineInstallationViolations,
  roleViolations,
  root,
  runnerBrowserViolations,
  typeFileName,
  wildcardExportViolation,
} from './architecture.mjs';

test('runner rejects concrete source imports by package and relative path', () => {
  const runner = resolve(root, 'packages/extractor-runner/src/registry.ts');

  for (const specifier of ['@manga-happiness/mangalivre', '@manga-happiness/mangaflix', '../../../extensions/pt/mangalivre/src/index.js']) {
    assert.match(importViolation(runner, specifier), /cannot import/);
  }

  assert.equal(importViolation(runner, '@manga-happiness/extractor-sdk'), undefined);
  assert.equal(importViolation(runner, '@manga-happiness/source-runtime'), undefined);
});

test('frontend layers keep core and shared independent from features', () => {
  const app = (path) => resolve(root, 'frontend/src/app', path);
  const cases = [
    [app('core/api/catalog-api.ts'), '../../shared/presentation/ui-number.js', /core cannot/],
    [app('core/library/library-entries.ts'), '../../features/library/x.js', /core cannot/],
    [app('shared/ui/manga-cover/manga-cover.ts'), '../../../features/catalog/a.js', /shared/],
    [app('shared/presentation/ui-date.ts'), '../../shell/shell.js', /shared cannot/],
    [app('features/library/manga-page/manga-page.ts'), '../../../shell/shell.js', /shell/],
    [app('features/library/manga-page/manga-page.ts'), '../../catalog/data-access/search-context.js', /private state of feature catalog/],
  ];

  for (const [file, specifier, reason] of cases) {
    assert.match(importViolation(file, specifier) ?? '', reason, `${file} -> ${specifier}`);
  }

  for (const [file, specifier] of [
    [app('features/library/manga-page/manga-page.ts'), '../../catalog/manga-details/manga-details.js'],
    [app('features/catalog/search-page/search-page.ts'), '../data-access/catalog-search.js'],
    [app('shared/presentation/ui-number.ts'), '../../core/localization/language.js'],
    [app('shell/shell.ts'), '../features/catalog/search-page/search-page.js'],
  ]) {
    assert.equal(importViolation(file, specifier), undefined, `${file} -> ${specifier}`);
  }
});

test('frontend rejects access to runner, runtime and source packages', () => {
  const frontend = resolve(root, 'frontend/src/api.ts');

  for (const specifier of [
    '@manga-happiness/extractor-runner',
    '@manga-happiness/source-runtime',
    '@manga-happiness/runtime-protocol',
    '@manga-happiness/mangalivre',
    '../../packages/extractor-runner/src/index.js',
  ]) {
    assert.match(importViolation(frontend, specifier), /cannot import/);
  }
});

test('runner rejects legacy repository routes and the SDK repository index API', () => {
  const cases = [
    ['packages/extractor-runner/src/server.ts', "route('/v1/source-repositories/query')"],
    ['packages/extractor-runner/src/registry.ts', 'parseSourceRepositoryIndex(document)'],
    ['packages/source-packages/src/package-operations.ts', 'const index = sourceRepositoryIndex(url);'],
  ];

  for (const [file, code] of cases) {
    assert.match(distributionBoundaryViolations(resolve(root, file), code).join(), /artifacts/);
  }

  for (const [file, code] of [
    ['packages/extractor-runner/src/server.ts', "route('/v3/package-transfers')"],
    ['packages/source-packages/src/package-operations.ts', 'prepare(artifactId, manifest)'],
    ['packages/source-distribution/src/distribution.ts', 'parseSourceRepositoryIndex(document)'],
    ['packages/extractor-runner/src/runner.ts', 'runtime.fetchImage(request)'],
  ]) {
    assert.deepEqual(distributionBoundaryViolations(resolve(root, file), code), []);
  }
});

test('only standalone tools reach remote distribution and the local package installer', () => {
  const runner = resolve(root, 'packages/extractor-runner/src/registry.ts');
  const lifecycle = resolve(root, 'packages/source-packages/src/package-operations.ts');

  assert.match(importViolation(runner, '@manga-happiness/source-distribution'), /cannot import/);
  assert.match(importViolation(lifecycle, '@manga-happiness/source-distribution'), /cannot import/);
  assert.equal(importViolation(runner, '@manga-happiness/source-packages'), undefined);
  assert.equal(
    importViolation(resolve(root, 'packages/source-distribution/src/packages.ts'), '@manga-happiness/source-packages'),
    undefined,
  );
  assert.match(
    dependencyViolations({
      name: '@manga-happiness/extractor-runner',
      dependencies: { '@manga-happiness/source-distribution': '0.1.0' },
    }).join(),
    /forbidden dependencies: @manga-happiness\/source-distribution/,
  );
  assert.deepEqual(
    dependencyViolations({
      name: '@manga-happiness/source-distribution',
      dependencies: { '@manga-happiness/source-packages': '0.1.0' },
    }),
    [],
  );
});

test('frontend uses the Kotlin API client for repository and runtime requests', () => {
  const feature = resolve(root, 'frontend/src/app/features/sources/source-page.ts');
  const api = resolve(root, 'frontend/src/app/core/api/source-management-api.ts');
  const runtimeApi = resolve(root, 'frontend/src/app/core/api/runtime-api.ts');
  const coordinator = resolve(root, 'frontend/src/app/core/runtime-status/sse-coordinator.ts');

  assert.match(distributionBoundaryViolations(feature, "fetch('/v3/installations')").join(), /API/);
  assert.match(distributionBoundaryViolations(feature, "import { HttpClient } from '@angular/common/http';").join(), /API/);
  assert.match(distributionBoundaryViolations(api, "this.http.get('https://example.test/index.json')").join(), /API paths/);
  assert.deepEqual(distributionBoundaryViolations(api, "this.http.get('/api/source-repositories')"), []);
  assert.deepEqual(distributionBoundaryViolations(feature, 'this.api.repositories()'), []);
  assert.deepEqual(distributionBoundaryViolations(runtimeApi, "new EventSource('/api/events')"), []);
  assert.match(distributionBoundaryViolations(coordinator, "new EventSource('/api/events')").join(), /API client/);
});

test('installation and execution preserve the standalone archive path', () => {
  const offline = resolve(
    root,
    'backend/infrastructure/src/main/kotlin/app/mangahappiness/infrastructure/distribution/FileSourcePackageStore.kt',
  );
  const runner = resolve(root, 'packages/extractor-runner/src/execution-packages.ts');
  const standalone = resolve(root, 'packages/source-distribution/src/packages.ts');

  assert.match(
    offlineInstallationViolations(offline, 'import app.mangahappiness.infrastructure.runtime.gateway.RunnerGateway').join(),
    /cannot depend/,
  );
  assert.deepEqual(offlineInstallationViolations(offline, 'val validator = PackageArchiveValidator()'), []);
  assert.match(importViolation(runner, 'node:zlib'), /cannot extract archives/);
  assert.match(
    runnerBrowserViolations(runner, "import { PlaywrightBrowserController } from '@manga-happiness/source-runtime';").join(),
    /solver process/,
  );
  assert.match(runnerBrowserViolations(runner, "await import('playwright');").join(), /solver process/);
  assert.match(runnerBrowserViolations(runner, "import { TrawlClient } from '@manga-happiness/source-runtime';").join(), /solver process/);
  assert.deepEqual(
    runnerBrowserViolations(
      resolve(root, 'packages/extractor-runner/src/composition/solver/solver-host.ts'),
      "import { PlaywrightBrowserController } from 'x';",
    ),
    [],
  );
  assert.match(importViolation(runner, 'zlib'), /cannot extract archives/);
  assert.equal(importViolation(resolve(root, 'packages/extractor-runner/test/package-fixtures.test.ts'), 'node:zlib'), undefined);
  assert.equal(importViolation(standalone, 'node:zlib'), undefined);
  assert.deepEqual(distributionBoundaryViolations(runner, 'importPackageFactory(prepared, revision)'), []);
});

test('package layers point inward and keep I/O in infrastructure', () => {
  const sdk = (path) => resolve(root, 'packages/extractor-sdk/src', path);
  const runner = (path) => resolve(root, 'packages/extractor-runner/src', path);
  const model = sdk('domain/models/catalog/catalog-entries.ts');
  const rule = sdk('domain/services/chapter-references.ts');
  const rejected = [
    [model, 'tough-cookie', {}, /third-party/],
    [model, 'node:crypto', {}, /cannot use node:crypto/],
    [model, '../../services/json-values.js', {}, /domain\/models cannot import domain\/services/],
    [rule, '../../application/ports/source.js', {}, /domain\/services cannot import application\/ports/],
    [rule, 'node:fs/promises', {}, /belong to infrastructure/],
    [model, '@manga-happiness/runtime-protocol', {}, /shared kernel/],
    [sdk('application/models/resolved-image.ts'), '../ports/source.js', {}, /application\/models cannot import application\/ports/],
    [sdk('application/ports/source.ts'), '../services/catalog.js', {}, /cannot import application\/services/],
    [sdk('application/ports/source.ts'), 'node:stream', {}, /belong to infrastructure/],
    [sdk('application/services/catalog.ts'), '../../infrastructure/time/system-clock.js', {}, /cannot import infrastructure/],
    [sdk('application/services/catalog.ts'), '../../composition/context.js', {}, /cannot import composition/],
    [sdk('application/services/images.ts'), '../../index.js', {}, /package entry/],
    [sdk('application/services/images.ts'), 'node:fs/promises', {}, /belong to infrastructure/],
    [sdk('infrastructure/time/system-clock.ts'), '../../composition/context.js', {}, /cannot import composition/],
    [runner('application/services/sessions.ts'), '@manga-happiness/source-runtime', {}, /only as types/],
  ];

  for (const [file, specifier, options, reason] of rejected) {
    assert.match(layerViolation(file, specifier, options) ?? '', reason, `${file} -> ${specifier}`);
  }

  const accepted = [
    [sdk('domain/models/catalog/invalid-reference-error.ts'), '../json/json-values.js', {}],
    [rule, '../models/catalog/catalog-entries.js', {}],
    [resolve(root, 'packages/source-packages/src/domain/services/package-journal-records.ts'), 'node:crypto', {}],
    [runner('domain/models/runtime/runner-error.ts'), '@manga-happiness/extractor-sdk', {}],
    [sdk('application/models/resolved-image.ts'), '../../domain/models/http/http-messages.js', {}],
    [sdk('application/ports/source.ts'), '../models/resolved-image.js', {}],
    [sdk('application/ports/source-context.ts'), '../stores/acquisition-references.js', {}],
    [sdk('application/services/catalog.ts'), '../ports/source.js', {}],
    [runner('application/services/source-operations.ts'), 'node:crypto', {}],
    [runner('application/ports/package-transfer-endpoint.ts'), 'node:stream', { typeOnly: true }],
    [runner('application/services/sessions.ts'), '@manga-happiness/runtime-protocol', {}],
    [runner('application/services/sessions.ts'), '@manga-happiness/source-packages', {}],
    [runner('application/models/source-binding.ts'), '@manga-happiness/source-runtime', { typeOnly: true }],
    [sdk('infrastructure/http/default-http-transport.ts'), 'undici', {}],
    [sdk('infrastructure/time/system-clock.ts'), '../../application/ports/source-context.js', {}],
    [sdk('composition/context.ts'), '../infrastructure/time/system-clock.js', {}],
    [sdk('index.ts'), './composition/context.js', {}],
    [sdk('domain/services/chapter-references.test.ts'), '../../infrastructure/time/system-clock.js', {}],
    [resolve(root, 'packages/runtime-protocol/src/schemas.ts'), 'ajv', {}],
  ];

  for (const [file, specifier, options] of accepted) {
    assert.equal(layerViolation(file, specifier, options), undefined, `${file} -> ${specifier}`);
  }
});

test('package modules live in the backend layer folders except in the wire contract package', () => {
  const sdk = (path) => resolve(root, 'packages/extractor-sdk/src', path);

  for (const file of [
    sdk('http.ts'),
    sdk('domain/models.ts'),
    sdk('domain/models/manga.ts'),
    sdk('domain/helpers.ts'),
    sdk('application/helpers.ts'),
    sdk('application/adapters/clock.ts'),
    sdk('infrastructure/clock.ts'),
  ]) {
    assert.match(layerPlacementViolation(file) ?? '', /domain\/models\/<concept>/, file);
  }

  for (const file of [
    sdk('index.ts'),
    sdk('domain/models/catalog/catalog-entries.ts'),
    sdk('domain/services/settings.ts'),
    sdk('application/models/resolved-image.ts'),
    sdk('application/ports/source.ts'),
    sdk('application/stores/acquisition-references.ts'),
    resolve(root, 'packages/source-packages/src/application/repositories/package-execution-catalog.ts'),
    sdk('application/services/catalog.ts'),
    sdk('infrastructure/sessions/memory-session.ts'),
    sdk('composition/context.ts'),
    resolve(root, 'packages/extractor-runner/src/composition/http/server.ts'),
    resolve(root, 'packages/runtime-protocol/src/schemas.ts'),
    resolve(root, 'packages/extractor-runner/test/controlled.ts'),
    resolve(root, 'frontend/src/app/app.routes.ts'),
  ]) {
    assert.equal(layerPlacementViolation(file), undefined, file);
  }
});

test('each layer holds only declarations of its role', () => {
  const runner = (path) => resolve(root, 'packages/extractor-runner/src', path);
  const source = (code) => ts.createSourceFile('module.ts', code, ts.ScriptTarget.Latest, true);
  const rejected = [
    [runner('application/ports/runtime-events.ts'), 'export class EventJournal {}', /declares only interfaces and types/],
    [runner('application/models/binary-transfer.ts'), 'export const empty = {};', /declares only interfaces and types/],
    [runner('application/stores/x.ts'), 'export function load() {}', /declares only interfaces and types/],
    [runner('domain/models/runtime/runner-error.ts'), 'export function publicError() {}', /move function publicError to domain\/services/],
    [runner('domain/models/runtime/runner-error.ts'), 'export const terminal = (state: string) => !!state;', /move function terminal/],
    [
      runner('application/services/events.ts'),
      'export class EventJournal implements RuntimeEventFeed {}',
      /EventJournal implements RuntimeEventFeed; adapters live in infrastructure/,
    ],
    [runner('domain/services/x.ts'), 'export class Store implements SessionStore {}', /adapters live in infrastructure/],
  ];

  for (const [file, code, reason] of rejected) {
    assert.match(roleViolations(file, source(code)).join(), reason, `${file}: ${code}`);
  }

  const accepted = [
    [runner('application/ports/runtime-event-feed.ts'), 'export interface RuntimeEventFeed {}\ntype Listener = () => void;'],
    [runner('domain/models/runtime/runner-error.ts'), 'export class RunnerError extends Error {}\nconst LIMIT = 8;'],
    [runner('domain/models/solver/solver-queue-max-limit.ts'), 'export const SOLVER_QUEUE_MAX_LIMIT = 8;'],
    [runner('domain/services/operations.ts'), 'export const isTerminal = (state: string) => !!state;'],
    [runner('infrastructure/events/event-journal.ts'), 'export class EventJournal implements RuntimeEventFeed {}'],
    [runner('composition/runner.ts'), 'export class Runner implements RunnerApi {}'],
    [runner('application/services/sessions.test.ts'), 'class Fake implements SessionStore {}\nexport class Other {}'],
    [runner('index.ts'), "export { Runner } from './composition/runner.js';"],
  ];

  for (const [file, code] of accepted) {
    assert.deepEqual(roleViolations(file, source(code)), [], `${file}: ${code}`);
  }
});

test('package entries list public exports by name', () => {
  const statement = (code) => ts.createSourceFile('index.ts', code, ts.ScriptTarget.Latest, true).statements[0];
  const entry = resolve(root, 'packages/extractor-sdk/src/index.ts');

  assert.match(wildcardExportViolation(entry, statement("export * from './domain/models.js';")) ?? '', /by name/);
  assert.match(
    wildcardExportViolation(resolve(root, 'packages/runtime-protocol/src/index.ts'), statement("export * from './types.js';")) ?? '',
    /by name/,
  );
  assert.equal(wildcardExportViolation(entry, statement("export { SourceError } from './domain/errors.js';")), undefined);
  assert.equal(wildcardExportViolation(resolve(root, 'frontend/src/app/index.ts'), statement("export * from './x.js';")), undefined);
  assert.equal(isTypeOnlyDeclaration(statement("import { type A, type B } from './a.js';")), true);
  assert.equal(isTypeOnlyDeclaration(statement("import { type A, B } from './a.js';")), false);
  assert.equal(isTypeOnlyDeclaration(statement("export type { A } from './a.js';")), true);
});

test('each exported type has its own file named after it', () => {
  const runner = (path) => resolve(root, 'packages/extractor-runner/src', path);
  const source = (code) => ts.createSourceFile('module.ts', code, ts.ScriptTarget.Latest, true);

  assert.equal(typeFileName('ImageTransferService'), 'image-transfer-service');
  assert.equal(typeFileName('HttpTransportOptions'), 'http-transport-options');
  assert.equal(typeFileName('SOLVER_QUEUE_MAX_LIMIT'), 'solver-queue-max-limit');

  const rejected = [
    [
      runner('application/services/image-transfers.ts'),
      'export class ImageTransferService {}',
      /ImageTransferService lives in image-transfer-service\.ts/,
    ],
    [
      runner('application/ports/runtime-event-feed.ts'),
      'export interface RuntimeEventFeed {}\nexport interface RuntimeEventPublisher {}',
      /one exported type per file: move RuntimeEventPublisher/,
    ],
    [runner('composition/runner.ts'), 'export class Runner {}\nexport function createRunner() {}', /exports only that type/],
  ];

  for (const [file, code, reason] of rejected) {
    assert.match(fileNamingViolations(file, source(code)).join(), reason, `${file}: ${code}`);
  }

  for (const [file, code] of [
    [runner('application/services/image-transfer-service.ts'), 'export class ImageTransferService {}\nconst helper = 1;'],
    [runner('domain/services/operations.ts'), 'export const isTerminal = () => true;\nexport function canonical() {}'],
    [runner('composition/main.ts'), 'await start();'],
    [runner('application/services/image-transfers.test.ts'), 'export class Fake {}\nexport class Other {}'],
  ]) {
    assert.deepEqual(fileNamingViolations(file, source(code)), [], `${file}: ${code}`);
  }
});
