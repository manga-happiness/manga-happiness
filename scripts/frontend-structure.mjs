import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs';
import { basename, dirname, join, posix, relative, resolve, sep } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { HtmlParser } from '@angular/compiler';
import ts from 'typescript';

// Read-only structural gate for Angular components. Every maintained component lives in
// <name>/<name>.ts with external <name>.html and <name>.scss in the same folder, one component
// per folder. Decorators are resolved through their '@angular/core' import, including aliases and
// namespace imports, rather than by matching names with regular expressions.
export const repository = fileURLToPath(new URL('../', import.meta.url));
export const defaultSourceRoot = resolve(repository, 'frontend/src');

const skipped = new Set(['node_modules', 'dist', 'build', '.angular', 'coverage']);

function* maintainedFiles(directory) {
  for (const entry of readdirSync(directory, { withFileTypes: true })) {
    if (skipped.has(entry.name)) {
      continue;
    }

    const path = resolve(directory, entry.name);

    if (entry.isDirectory()) {
      yield* maintainedFiles(path);
    } else if (entry.isFile()) {
      yield path;
    }
  }
}

function componentBindings(source) {
  const names = new Set();
  const namespaces = new Set();

  for (const statement of source.statements) {
    if (!ts.isImportDeclaration(statement)) {
      continue;
    }

    if (!ts.isStringLiteral(statement.moduleSpecifier)) {
      continue;
    }

    if (statement.moduleSpecifier.text !== '@angular/core') {
      continue;
    }

    const clause = statement.importClause;

    if (!clause || clause.isTypeOnly || !clause.namedBindings) {
      continue;
    }

    if (ts.isNamespaceImport(clause.namedBindings)) {
      namespaces.add(clause.namedBindings.name.text);
    } else {
      for (const element of clause.namedBindings.elements) {
        if (!element.isTypeOnly && (element.propertyName ?? element.name).text === 'Component') {
          names.add(element.name.text);
        }
      }
    }
  }

  return { names, namespaces };
}

function componentMetadata(decorator, bindings) {
  const call = decorator.expression;

  if (!ts.isCallExpression(call)) {
    return undefined;
  }

  const callee = call.expression;
  const matches =
    (ts.isIdentifier(callee) && bindings.names.has(callee.text)) ||
    (ts.isPropertyAccessExpression(callee) &&
      ts.isIdentifier(callee.expression) &&
      bindings.namespaces.has(callee.expression.text) &&
      callee.name.text === 'Component');

  if (!matches) {
    return undefined;
  }

  return { argument: call.arguments[0] };
}

function properties(literal) {
  const result = new Map();

  for (const property of literal.properties) {
    const name = property.name;
    const key = name && (ts.isIdentifier(name) || ts.isStringLiteral(name)) ? name.text : undefined;

    if (key) {
      result.set(key, property);
    }
  }

  return result;
}

const stringValue = (property) =>
  property && ts.isPropertyAssignment(property) && ts.isStringLiteralLike(property.initializer) ? property.initializer.text : undefined;

const isFile = (path) => existsSync(path) && statSync(path).isFile();

const iconGlyph = /[←→↑↓↗‹›✓✕×▥▤◫◉⌕⚙⛨⇄↻]/gu;
const isLucideSvg = (node) => node.name === ':svg:svg' && node.attrs.some(({ name }) => /^lucide[A-Z]\w*$/.test(name));

function checkTemplateIcons(content, file, report) {
  const { rootNodes } = new HtmlParser().parse(content, file, { tokenizeBlocks: true });

  function visit(node) {
    const line = node.sourceSpan.start.line + 1;

    if (node.name === ':svg:svg' && !isLucideSvg(node)) {
      report(line, '<svg> requires a Lucide icon');
    }

    if (
      node.name === 'p-button' &&
      node.attrs.some(({ name }) => name === 'loading' || name === '[loading]') &&
      !node.children.some(
        (child) =>
          child.name === 'ng-template' && child.attrs.some(({ name }) => name === '#loadingicon') && child.children.some(isLucideSvg),
      )
    ) {
      report(line, '<p-button> with loading requires a #loadingicon template with a Lucide icon');
    }

    for (const child of node.children ?? []) {
      visit(child);
    }
  }

  for (const node of rootNodes) {
    visit(node);
  }

  for (const match of content.matchAll(iconGlyph)) {
    report(content.slice(0, match.index).split('\n').length, `forbidden icon glyph '${match[0]}'`);
  }
}

function checkTranslationIcons(content, report) {
  for (const match of content.matchAll(/("(?:[^"\\]|\\.)*")(\s*:)?/g)) {
    if (match[2]) {
      continue;
    }

    for (const glyph of JSON.parse(match[1]).matchAll(iconGlyph)) {
      report(content.slice(0, match.index).split('\n').length, `forbidden icon glyph '${glyph[0]}'`);
    }
  }
}

/**
 * Lines of `source` holding a string or template literal that starts with `/api/`: the server is
 * addressed relative to `<base href>` (`api/...`), which carries the deployment prefix.
 */
function absoluteApiLiterals(source) {
  const lines = [];
  const visit = (node) => {
    if (
      (ts.isStringLiteral(node) || ts.isNoSubstitutionTemplateLiteral(node) || ts.isTemplateHead(node)) &&
      node.text.startsWith('/api/')
    ) {
      lines.push(source.getLineAndCharacterOfPosition(node.getStart()).line + 1);
    }

    ts.forEachChild(node, visit);
  };

  visit(source);

  return lines;
}

const API_LITERAL_MESSAGE = "address the server relative to <base href> ('api/...'), never '/api/...'";

/**
 * The served index keeps exactly one `<base href="/">`: the server rewrites it to the deployment
 * prefix and refuses an index without it.
 */
function checkIndexBase(content) {
  const bases = content.match(/<base\b/gi)?.length ?? 0;
  const roots = content.match(/<base\s+href="\/"/g)?.length ?? 0;

  return bases === 1 && roots === 1
    ? []
    : ['frontend/src/index.html: keep exactly one <base href="/"> (the server rewrites it to the prefix)'];
}

/**
 * Returns sorted diagnostics without touching any file.
 * @param {string} sourceRoot directory scanned recursively (default: frontend/src)
 */
export function checkStaticDelivery(workspace, directory) {
  const project = workspace.projects?.management;
  const build = project?.architect?.build;
  const production = build?.configurations?.production;
  const problems = [];

  if (production?.outputHashing !== 'all') {
    problems.push('frontend/angular.json: production must set outputHashing to "all"');
  }

  // Critical CSS inlining loads the stylesheet through inline code in index.html (a script that
  // swaps `media`, or an `onload` handler), which the server's content security policy
  // (`script-src 'self'`) blocks. Optimization is on unless disabled.
  const optimization = production?.optimization ?? build?.options?.optimization ?? true;
  const styles = typeof optimization === 'object' && optimization !== null ? (optimization.styles ?? true) : optimization;
  const inlineCritical = typeof styles === 'object' && styles !== null ? (styles.inlineCritical ?? true) : styles;

  if (inlineCritical !== false) {
    problems.push('frontend/angular.json: production must set optimization.styles.inlineCritical to false');
  }

  for (const asset of production?.assets ?? build?.options?.assets ?? []) {
    let output = asset.output ?? '';

    if (typeof asset === 'string') {
      const input = resolve(directory, asset);
      const source = resolve(directory, project.sourceRoot ?? join(project.root ?? '', 'src'));

      output = relative(source, isFile(input) ? dirname(input) : input);
    }

    const destination = posix.resolve('/', output.replaceAll('\\', '/')).toLowerCase();

    if (destination === '/' || destination === '/media' || destination.startsWith('/media/')) {
      problems.push(`frontend/angular.json: asset ${JSON.stringify(asset)} copies into a reserved output (${destination})`);
    }
  }

  return problems;
}

export function checkFrontendStructure(sourceRoot = defaultSourceRoot) {
  const directory = resolve(repository, 'frontend');
  const problems =
    sourceRoot === defaultSourceRoot
      ? checkStaticDelivery(JSON.parse(readFileSync(join(directory, 'angular.json'), 'utf8')), directory)
      : [];
  const owners = new Map();
  let components = 0;
  const application = resolve(sourceRoot, 'app');
  const index = resolve(sourceRoot, 'index.html');

  if (sourceRoot === defaultSourceRoot || isFile(index)) {
    problems.push(...checkIndexBase(isFile(index) ? readFileSync(index, 'utf8') : ''));
  }

  const display = (path) => relative(repository, path).replaceAll('\\', '/');

  for (const file of maintainedFiles(sourceRoot)) {
    const reportIcon = (line, message) => problems.push(`${display(file)}:${line} ${message}`);

    const maintainedApplication = file.startsWith(application + sep) && !/\.(d|test|spec)\.ts$/.test(file);

    if (file.endsWith('.html')) {
      const content = readFileSync(file, 'utf8');

      checkTemplateIcons(content, display(file), reportIcon);

      if (maintainedApplication) {
        content.split('\n').forEach((line, at) => {
          if (/["'`]\/api\//.test(line)) {
            reportIcon(at + 1, API_LITERAL_MESSAGE);
          }
        });
      }
    }

    if (dirname(file) === resolve(sourceRoot, 'i18n') && file.endsWith('.json')) {
      checkTranslationIcons(readFileSync(file, 'utf8'), reportIcon);
    }

    if (!file.endsWith('.ts') || /\.(d|test|spec)\.ts$/.test(file)) {
      continue;
    }

    const source = ts.createSourceFile(file, readFileSync(file, 'utf8'), ts.ScriptTarget.Latest, true, ts.ScriptKind.TS);

    if (maintainedApplication) {
      absoluteApiLiterals(source).forEach((line) => reportIcon(line, API_LITERAL_MESSAGE));
    }

    const bindings = componentBindings(source);

    if (!bindings.names.size && !bindings.namespaces.size) {
      continue;
    }

    const visit = (node) => {
      if (ts.isClassDeclaration(node)) {
        for (const decorator of ts.getDecorators(node) ?? []) {
          const metadata = componentMetadata(decorator, bindings);

          if (!metadata) {
            continue;
          }

          components++;
          const name = node.name?.text ?? '(anonymous)';
          const at = `${display(file)}:${source.getLineAndCharacterOfPosition(decorator.getStart()).line + 1}`;
          const report = (message) => problems.push(`${at} ${name}: ${message}`);
          const folder = dirname(file);
          const base = basename(file, '.ts');

          owners.set(folder, [...(owners.get(folder) ?? []), `${name} (${display(file)})`]);

          if (basename(folder) !== base) {
            report(`component file must be ${base}/${base}.ts inside its own folder`);
          }

          if (!metadata.argument || !ts.isObjectLiteralExpression(metadata.argument)) {
            report('component metadata must be an object literal');
            continue;
          }

          const declared = properties(metadata.argument);

          for (const [key, message] of [
            ['template', 'inline template is forbidden; use templateUrl'],
            ['styles', 'inline styles are forbidden; use styleUrl'],
            ['styleUrls', 'use a single styleUrl pointing to the component SCSS file'],
            ['encapsulation', 'keep the default emulated view encapsulation'],
          ]) {
            if (declared.has(key)) {
              report(message);
            }
          }

          for (const [key, extension] of [
            ['templateUrl', 'html'],
            ['styleUrl', 'scss'],
          ]) {
            const expected = `./${base}.${extension}`;
            const value = stringValue(declared.get(key));

            if (value === undefined) {
              report(`${key} must be the string '${expected}'`);
            } else if (value !== expected) {
              report(`${key} '${value}' must reference '${expected}' in the component folder`);
            }

            const resource = join(folder, `${base}.${extension}`);

            if (!isFile(resource)) {
              report(`missing required file ${display(resource)}`);
            } else if (extension === 'scss' && readFileSync(resource, 'utf8').includes('::ng-deep')) {
              report(`${display(resource)} must not use ::ng-deep`);
            }
          }
        }
      }

      ts.forEachChild(node, visit);
    };

    visit(source);
  }

  for (const [folder, names] of owners) {
    if (names.length > 1) {
      problems.push(`${display(folder)}: one component per folder is allowed; found ${names.join(', ')}`);
    }
  }

  return { components, problems: problems.sort() };
}

if (process.argv[1] && pathToFileURL(resolve(process.argv[1])).href === import.meta.url) {
  const { components, problems } = checkFrontendStructure(process.argv[2] ? resolve(process.argv[2]) : defaultSourceRoot);

  if (problems.length) {
    console.error(problems.join('\n'));
    process.exitCode = 1;
  } else {
    console.log(`Frontend structure: ${components} components passed.`);
  }
}
