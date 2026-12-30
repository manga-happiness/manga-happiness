import { readFileSync, readdirSync } from 'node:fs';
import { builtinModules } from 'node:module';
import { basename, dirname, isAbsolute, relative, resolve, sep } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import ts from 'typescript';

export const root = fileURLToPath(new URL('../', import.meta.url));
const workspacePaths = JSON.parse(readFileSync(resolve(root, 'package.json'), 'utf8')).workspaces;
const workspaces = workspacePaths.map((path) => ({
  path: resolve(root, path),
  ...JSON.parse(readFileSync(resolve(root, path, 'package.json'), 'utf8')),
}));
const allowed = {
  'extractor-sdk': [],
  'source-runtime': ['extractor-sdk'],
  // Package lifecycle shared by the runner and standalone tools.
  'source-packages': ['extractor-sdk'],
  // Standalone-only preparation and remote distribution; the runner never declares it.
  'source-distribution': ['extractor-sdk', 'source-packages'],
  'runtime-protocol': [],
  'extractor-runner': ['extractor-sdk', 'source-runtime', 'source-packages', 'runtime-protocol'],
  'extractor-testkit': ['extractor-sdk', 'source-runtime'],
  frontend: [],
};
const shortName = (name) => name.replace('@manga-happiness/', '');
const within = (base, file) => {
  const rel = relative(base, file);

  return rel === '' || (!rel.startsWith(`..${sep}`) && rel !== '..' && !isAbsolute(rel));
};
const ownerOf = (file) => workspaces.find((workspace) => within(workspace.path, file));
const isTest = (file) => /\.(test|spec)\.[cm]?[jt]s$/.test(file);

// Layers of the TypeScript packages mirror the backend vocabulary (see AGENTS.md).
// Dependencies point inward.
const packagesRoot = resolve(root, 'packages');
const layerExempt = new Set(['runtime-protocol']);
// Inner layers first: a module may import its own layer and every layer ranked before it.
const layerRank = {
  'domain/models': 0,
  'domain/services': 1,
  'application/models': 2,
  'application/ports': 3,
  'application/stores': 3,
  'application/repositories': 3,
  'application/services': 4,
  infrastructure: 5,
  composition: 6,
  index: 7,
};
const domainLayers = new Set(['domain/models', 'domain/services']);
// Application layers that only declare interfaces and types.
const contractLayers = new Set(['application/models', 'application/ports', 'application/stores', 'application/repositories']);
const applicationLayers = new Set([...contractLayers, 'application/services']);
// Node built-ins without I/O usable as values; changing these lists is a reviewed decision.
const domainBuiltins = new Set(['node:crypto']);
const applicationBuiltins = new Set(['node:crypto', 'node:events', 'node:timers/promises', 'node:util']);
// Workspaces whose values the application layer may use; any other allowed workspace is type-only.
const applicationKernel = new Set(['extractor-sdk', 'runtime-protocol', 'source-packages']);

/** Layer of a package source file, `stray` outside the layers, undefined when not layered. */
export function layerOf(file) {
  const owner = ownerOf(file);

  if (!owner || !within(packagesRoot, owner.path) || layerExempt.has(shortName(owner.name))) {
    return undefined;
  }

  const source = resolve(owner.path, 'src');

  if (!within(source, file)) {
    return undefined;
  }

  const parts = relative(source, file).split(sep);
  const [first = '', second = ''] = parts;

  // Import specifiers name the emitted `.js` file of a `.ts` module.
  if (parts.length === 1 && /^index\.[cm]?[jt]s$/.test(first)) {
    return 'index';
  }

  if (first === 'domain' && second === 'models') {
    // Domain models are grouped by concept: domain/models/<concept>/<module>.
    return parts.length >= 4 ? 'domain/models' : 'stray';
  }

  if (first === 'domain' && second === 'services') {
    return parts.length >= 3 ? 'domain/services' : 'stray';
  }

  if (first === 'application' && parts.length >= 3 && applicationLayers.has(`application/${second}`)) {
    return `application/${second}`;
  }

  if (first === 'infrastructure') {
    // Adapters are grouped by area: infrastructure/<area>/<module>.
    return parts.length >= 3 ? 'infrastructure' : 'stray';
  }

  if (first === 'composition' && parts.length >= 2) {
    return 'composition';
  }

  return 'stray';
}

export function layerPlacementViolation(file) {
  if (layerOf(file) !== 'stray') {
    return undefined;
  }

  return 'package modules live in domain/models/<concept>/, domain/services/, application/{models,ports,stores,repositories,services}/, infrastructure/<area>/ or composition/';
}

export function layerViolation(file, specifier, { typeOnly = false } = {}) {
  const layer = layerOf(file);

  if (!layer || layer === 'stray' || isTest(file)) {
    return undefined;
  }

  if (specifier.startsWith('.')) {
    const target = layerOf(resolve(dirname(file), specifier));

    if (!target || target === 'stray' || layerRank[target] <= layerRank[layer]) {
      return undefined;
    }

    return `${layer} cannot import ${target === 'index' ? 'the package entry' : target}: ${specifier}`;
  }

  const builtin = specifier.startsWith('node:') || builtinModules.includes(specifier.split('/')[0]);

  if (builtin) {
    const name = specifier.startsWith('node:') ? specifier : `node:${specifier}`;
    // Contracts may name Node types (a stream parameter); only values perform I/O.
    const allowed =
      (layer === 'domain/services' && domainBuiltins.has(name)) ||
      (contractLayers.has(layer) && typeOnly) ||
      (layer === 'application/services' && (typeOnly || applicationBuiltins.has(name))) ||
      layer === 'infrastructure' ||
      layer === 'composition';

    return allowed ? undefined : `${layer} cannot use ${specifier}; I/O and runtime hooks belong to infrastructure`;
  }

  if (specifier.startsWith('@manga-happiness/')) {
    const workspace = shortName(specifier.split('/').slice(0, 2).join('/'));

    if (domainLayers.has(layer) && workspace !== 'extractor-sdk') {
      return `${layer} may only import the SDK shared kernel: ${specifier}`;
    }

    if (applicationLayers.has(layer) && !typeOnly && !applicationKernel.has(workspace)) {
      return `${layer} may import ${specifier} only as types; its values belong to infrastructure or composition`;
    }

    return undefined;
  }

  if (domainLayers.has(layer) || applicationLayers.has(layer)) {
    return `${layer} cannot import the third-party library ${specifier}`;
  }

  return undefined;
}

const isFunctionValue = (node) => !!node && (ts.isArrowFunction(node) || ts.isFunctionExpression(node));

/** Declarations that do not belong to the role of their layer. */
export function roleViolations(file, source) {
  const layer = layerOf(file);

  if (!layer || layer === 'stray' || isTest(file)) {
    return [];
  }

  const errors = [];

  for (const node of source.statements) {
    const name =
      node.name?.getText(source) ??
      (ts.isVariableStatement(node)
        ? node.declarationList.declarations.map((declaration) => declaration.name.getText(source)).join(', ')
        : '');

    if (contractLayers.has(layer)) {
      const declaresValue =
        ts.isClassDeclaration(node) || ts.isFunctionDeclaration(node) || ts.isVariableStatement(node) || ts.isEnumDeclaration(node);

      if (declaresValue) {
        errors.push(`${layer} declares only interfaces and types; move ${name || 'this value'} to its layer`);
      }
    }

    if (layer === 'domain/models') {
      const isFunction =
        ts.isFunctionDeclaration(node) ||
        (ts.isVariableStatement(node) && node.declarationList.declarations.some((declaration) => isFunctionValue(declaration.initializer)));

      if (isFunction) {
        errors.push(`domain/models holds data and domain objects; move function ${name || 'values'} to domain/services`);
      }
    }

    const implemented = ts.isClassDeclaration(node)
      ? node.heritageClauses?.filter((clause) => clause.token === ts.SyntaxKind.ImplementsKeyword)
      : undefined;

    if (implemented?.length && layer !== 'infrastructure' && layer !== 'composition') {
      const ports = implemented.flatMap((clause) => clause.types.map((type) => type.getText(source)));

      errors.push(`${name} implements ${ports.join(', ')}; adapters live in infrastructure/<area>/`);
    }
  }

  return [...errors, ...fileNamingViolations(file, source)];
}

/** File name of a type: the kebab-case of its name (`ImageTransferService` -> `image-transfer-service`). */
export const typeFileName = (name) =>
  name
    .replace(/([a-z0-9])([A-Z])/g, '$1-$2')
    .replace(/([A-Z])([A-Z][a-z])/g, '$1-$2')
    .replace(/_/g, '-')
    .toLowerCase();

const isExportedNode = (node) => !!node.modifiers?.some((modifier) => modifier.kind === ts.SyntaxKind.ExportKeyword);
const isTypeNode = (node) =>
  ts.isClassDeclaration(node) || ts.isInterfaceDeclaration(node) || ts.isTypeAliasDeclaration(node) || ts.isEnumDeclaration(node);

/**
 * Like the backend, each exported type has its own file named after it, and that file exports
 * nothing else. Files without exported types group related functions or constants by concept.
 */
export function fileNamingViolations(file, source) {
  const layer = layerOf(file);

  if (!layer || layer === 'stray' || layer === 'index' || isTest(file)) {
    return [];
  }

  const exported = source.statements.filter((node) => isExportedNode(node) && !ts.isExportDeclaration(node));
  const types = exported.filter(isTypeNode);

  if (!types.length) {
    return [];
  }

  const typeNames = types.map((node) => node.name.getText(source));

  if (types.length > 1) {
    return [`one exported type per file: move ${typeNames.slice(1).join(', ')} to files named after them`];
  }

  const errors = [];
  const expected = typeFileName(typeNames[0]);

  if (basename(file).replace(/\.[cm]?ts$/, '') !== expected) {
    errors.push(`${typeNames[0]} lives in ${expected}.ts`);
  }

  if (exported.length > 1) {
    errors.push(`the file of ${typeNames[0]} exports only that type; move its functions and constants to their own file`);
  }

  return errors;
}

/** Wildcard re-exports hide the public surface of a package entry. */
export function wildcardExportViolation(file, node) {
  if (!within(packagesRoot, file) || isTest(file) || !ts.isExportDeclaration(node) || node.exportClause || !node.moduleSpecifier) {
    return undefined;
  }

  return 'list public exports by name instead of export *';
}

/** Whether an import or export declaration only carries types. */
export function isTypeOnlyDeclaration(node) {
  if (ts.isImportDeclaration(node)) {
    const clause = node.importClause;

    if (!clause) {
      return false;
    }

    if (clause.isTypeOnly) {
      return true;
    }

    const bindings = clause.namedBindings;

    return (
      !clause.name &&
      !!bindings &&
      ts.isNamedImports(bindings) &&
      bindings.elements.length > 0 &&
      bindings.elements.every((element) => element.isTypeOnly)
    );
  }

  if (ts.isExportDeclaration(node)) {
    if (node.isTypeOnly) {
      return true;
    }

    const clause = node.exportClause;

    return !!clause && ts.isNamedExports(clause) && clause.elements.length > 0 && clause.elements.every((element) => element.isTypeOnly);
  }

  return false;
}

// Angular application layers (frontend/src/app): core holds cross-cutting services and the public
// API client, shared holds reusable presentation, features own screens and their state.
const frontendApp = resolve(root, 'frontend/src/app');
const runnerSource = resolve(root, 'packages/extractor-runner/src');
const offlineInstaller = resolve(root, 'backend/infrastructure/src/main/kotlin/app/mangahappiness/infrastructure/distribution');
// Runner package preparation and execution: the runner itself and the package lifecycle it uses.
const runnerPreparation = [runnerSource, resolve(root, 'packages/source-packages/src')];

/**
 * The runner process never loads Playwright, Chromium control or the FlareSolverr client: they run
 * only in the solver process, whose entry point lives in `composition/solver/`.
 */
export function runnerBrowserViolations(file, sourceText) {
  if (!within(runnerSource, file) || within(resolve(runnerSource, 'composition/solver'), file) || /\.(test|spec)\.[cm]?[jt]s$/.test(file)) {
    return [];
  }

  const source = ts.createSourceFile(file, sourceText, ts.ScriptTarget.Latest, true);
  const errors = new Set();

  function visit(node) {
    if (ts.isIdentifier(node) && /^(PlaywrightBrowserController|FlareSolverrClient|TrawlClient|chromium)$/.test(node.text)) {
      errors.add(`the runner process cannot use ${node.text}; it belongs to the solver process`);
    }

    if (ts.isStringLiteralLike(node) && /^(?:playwright|playwright-core)(?:\/|$)/.test(node.text)) {
      errors.add(`the runner process cannot load ${node.text}; it belongs to the solver process`);
    }

    ts.forEachChild(node, visit);
  }

  visit(source);

  return [...errors];
}

export function distributionBoundaryViolations(file, sourceText) {
  if (/\.(test|spec)\.[cm]?[jt]s$/.test(file)) {
    return [];
  }

  const source = ts.createSourceFile(file, sourceText, ts.ScriptTarget.Latest, true);
  const errors = new Set();
  const preparation = runnerPreparation.some((path) => within(path, file));
  const frontend = within(frontendApp, file);
  const apiClient = within(resolve(frontendApp, 'core/api'), file);
  const language = resolve(frontendApp, 'core/localization/language.ts');
  const runtimeEvents = resolve(frontendApp, 'core/api/runtime-api.ts');
  // Remote distribution and the standalone installer live in source-distribution, which the
  // dependency matrix keeps away from the runner. The SDK's repository index API stays reachable.
  const distributionIdentifiers = /^(parseSourceRepositoryIndex|sourceRepository(?:Index|Query|Test|Authentication))$/;

  function visit(node) {
    if (
      preparation &&
      ((ts.isIdentifier(node) && distributionIdentifiers.test(node.text)) ||
        (ts.isStringLiteralLike(node) && /\/source-repositories(?:\/|$)/.test(node.text)))
    ) {
      errors.add('runner package preparation and execution must use confirmed artifacts');
    }

    if (frontend) {
      if (
        ts.isIdentifier(node) &&
        ((/^(fetch|XMLHttpRequest|WebSocket|axios)$/.test(node.text) &&
          (ts.isCallExpression(node.parent) || ts.isPropertyAccessExpression(node.parent) || ts.isNewExpression(node.parent))) ||
          (node.text === 'HttpClient' && !apiClient && file !== language) ||
          (node.text === 'EventSource' && file !== runtimeEvents))
      ) {
        errors.add('frontend network access must use the Kotlin application API client');
      }

      if (
        ts.isCallExpression(node) &&
        ts.isPropertyAccessExpression(node.expression) &&
        /^(get|post|put|patch|delete|request)$/.test(node.expression.name.text)
      ) {
        const target = node.arguments[0];

        if (target && ts.isStringLiteralLike(target) && /^(?:https?:\/\/|\/\/|\/v\d+\/)/i.test(target.text)) {
          errors.add('frontend HTTP calls must use application API paths');
        }
      }
    }

    ts.forEachChild(node, visit);
  }

  visit(source);

  return [...errors];
}

export function offlineInstallationViolations(file, sourceText) {
  if (!within(offlineInstaller, file)) {
    return [];
  }

  return /(?:app\.mangahappiness\.infrastructure\.runtime|\b(?:RunnerGateway|SourcePackageRuntime|RuntimeSourcePackageAdapter)\b)/.test(
    sourceText,
  )
    ? ['offline package installation cannot depend on the runner']
    : [];
}

function frontendArea(path) {
  if (!within(frontendApp, path)) {
    return undefined;
  }

  const [layer = '', feature = '', area = ''] = relative(frontendApp, path).split(sep);

  return { layer, feature: layer === 'features' ? feature : '', area };
}

export function frontendViolation(file, specifier) {
  const from = frontendArea(file);

  if (!from || !specifier.startsWith('.')) {
    return undefined;
  }

  const to = frontendArea(resolve(dirname(file), specifier));

  if (!to) {
    return undefined;
  }

  if (from.layer === 'core' && ['shared', 'features', 'shell'].includes(to.layer)) {
    return `frontend core cannot import ${to.layer}: ${specifier}`;
  }

  if (from.layer === 'shared' && ['features', 'shell'].includes(to.layer)) {
    return `frontend shared cannot import ${to.layer}: ${specifier}`;
  }

  if (from.layer === 'features' && to.layer === 'shell') {
    return `frontend features cannot import the shell: ${specifier}`;
  }

  if (from.layer === 'features' && to.layer === 'features' && from.feature !== to.feature && to.area === 'data-access') {
    return `feature ${from.feature} cannot use private state of feature ${to.feature}: ${specifier}`;
  }

  return undefined;
}

export function importViolation(file, specifier) {
  const owner = ownerOf(file);

  if (!owner) {
    return undefined;
  }

  const frontend = frontendViolation(file, specifier);

  if (frontend) {
    return frontend;
  }

  const from = shortName(owner.name);

  if (within(runnerSource, file) && !/\.(test|spec)\.[cm]?[jt]s$/.test(file) && /^(?:node:)?zlib$/.test(specifier)) {
    return `${owner.name} cannot extract archives; packages arrive as confirmed files: ${specifier}`;
  }

  if (/^@manga-happiness\/(?:mangalivre|mangaflix)(?:\/|$)/.test(specifier)) {
    return `${owner.name} cannot import a concrete source: ${specifier}`;
  }

  const named = workspaces.find((w) => specifier === w.name || specifier.startsWith(`${w.name}/`));
  const targetPath = specifier.startsWith('.') ? resolve(dirname(file), specifier) : undefined;
  const resolved = ts.resolveModuleName(specifier, file, { moduleResolution: ts.ModuleResolutionKind.NodeNext }, ts.sys).resolvedModule;
  const target = named ?? ownerOf(resolved?.resolvedFileName ?? targetPath ?? file);

  if (target && target.name !== owner.name && !allowed[from]?.includes(shortName(target.name))) {
    return `${owner.name} cannot import ${target.name}: ${specifier}`;
  }

  if (targetPath && !within(owner.path, targetPath) && !ownerOf(targetPath)) {
    return `${owner.name} cannot import outside a declared workspace: ${specifier}`;
  }

  if (['mangalivre', 'mangaflix'].includes(from)) {
    const isTest = /\.(test|spec)\.[cm]?[jt]s$/.test(file);

    if (!isTest && named && named.name !== '@manga-happiness/extractor-sdk') {
      return `Production extractors depend only on SDK/published source helpers: ${specifier}`;
    }

    if (!specifier.startsWith('.') && !named && !(isTest && /^(vitest|node:assert|node:test)(\/|$)/.test(specifier))) {
      return `Extractors depend only on the public SDK/published helpers: ${specifier}`;
    }
  }

  return undefined;
}

export const architecturePlugin = {
  rules: {
    boundaries: {
      meta: { type: 'problem', schema: [], messages: { forbidden: '{{reason}}' } },
      create(context) {
        const check = (node, value) => {
          if (typeof value !== 'string') {
            return;
          }

          const reason = importViolation(context.filename, value);

          if (reason) {
            context.report({ node, messageId: 'forbidden', data: { reason } });
          }
        };

        return {
          ImportDeclaration: (node) => check(node, node.source.value),
          ExportNamedDeclaration: (node) => node.source && check(node, node.source.value),
          ExportAllDeclaration: (node) => check(node, node.source.value),
          ImportExpression: (node) => check(node, node.source.value),
          CallExpression: (node) => {
            if (node.callee.name === 'require') {
              check(node, node.arguments[0]?.value);
            }
          },
        };
      },
    },
  },
};

const excluded = new Set(['node_modules', 'dist', 'build', '.angular', 'coverage']);

function* sourceFiles(directory) {
  for (const entry of readdirSync(directory, { withFileTypes: true })) {
    if (excluded.has(entry.name)) {
      continue;
    }

    const path = resolve(directory, entry.name);

    if (entry.isDirectory()) {
      yield* sourceFiles(path);
    } else if (/\.[cm]?[jt]sx?$/.test(entry.name)) {
      yield path;
    }
  }
}

/** Project dependencies a workspace manifest declares outside the allowed matrix. */
export function dependencyViolations(manifest) {
  const errors = [];
  const from = shortName(manifest.name);

  for (const section of ['dependencies', 'devDependencies', 'peerDependencies', 'optionalDependencies']) {
    for (const dep of Object.keys(manifest[section] ?? {})) {
      if (dep.startsWith('@manga-happiness/') && !allowed[from]?.includes(shortName(dep))) {
        errors.push(`${manifest.name} has forbidden ${section}: ${dep}`);
      }

      if (['mangalivre', 'mangaflix'].includes(from) && section !== 'devDependencies' && dep !== '@manga-happiness/extractor-sdk') {
        errors.push(`${manifest.name} must use SDK helpers rather than ${dep}`);
      }
    }
  }

  return errors;
}

export function checkArchitecture() {
  const errors = [];

  for (const entry of readdirSync(offlineInstaller)) {
    if (!entry.endsWith('.kt')) {
      continue;
    }

    const file = resolve(offlineInstaller, entry);

    for (const error of offlineInstallationViolations(file, readFileSync(file, 'utf8'))) {
      errors.push(`${relative(root, file)}: ${error}`);
    }
  }

  for (const workspace of workspaces) {
    errors.push(...dependencyViolations(workspace));

    for (const file of sourceFiles(workspace.path)) {
      const sourceText = readFileSync(file, 'utf8');

      for (const error of [...distributionBoundaryViolations(file, sourceText), ...runnerBrowserViolations(file, sourceText)]) {
        errors.push(`${relative(root, file)}: ${error}`);
      }

      const placement = layerPlacementViolation(file);

      if (placement) {
        errors.push(`${relative(root, file)}: ${placement}`);
      }

      const source = ts.createSourceFile(file, sourceText, ts.ScriptTarget.Latest, true);

      for (const error of roleViolations(file, source)) {
        errors.push(`${relative(root, file)}: ${error}`);
      }

      const visit = (node) => {
        let specifier;
        let typeOnly = false;

        if (ts.isImportDeclaration(node) || ts.isExportDeclaration(node)) {
          specifier = node.moduleSpecifier;
          typeOnly = isTypeOnlyDeclaration(node);
        }

        if (
          ts.isCallExpression(node) &&
          (node.expression.kind === ts.SyntaxKind.ImportKeyword || node.expression.getText(source) === 'require')
        ) {
          specifier = node.arguments[0];
        }

        if (specifier && ts.isStringLiteralLike(specifier)) {
          const reason = importViolation(file, specifier.text) ?? layerViolation(file, specifier.text, { typeOnly });

          if (reason) {
            errors.push(`${relative(root, file)}: ${reason}`);
          }
        }

        const wildcard = wildcardExportViolation(file, node);

        if (wildcard) {
          errors.push(`${relative(root, file)}: ${wildcard}`);
        }

        ts.forEachChild(node, visit);
      };

      visit(source);
    }
  }

  return errors;
}

if (process.argv[1] && pathToFileURL(resolve(process.argv[1])).href === import.meta.url) {
  const errors = checkArchitecture();

  if (errors.length) {
    console.error(errors.join('\n'));
    process.exitCode = 1;
  } else {
    console.log(`Architecture: ${workspaces.length} workspace manifests and source imports passed.`);
  }
}
