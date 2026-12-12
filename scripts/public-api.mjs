// Versioned public surface of each TypeScript package under packages/. The names exported by
// `src/index.ts` (marked as value or type) are compared with the committed
// `packages/<name>/public-api.json`. `--check` fails on any difference without rewriting files;
// the default mode synchronizes the committed lists.
import { readFileSync, writeFileSync } from 'node:fs';
import { basename, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import ts from 'typescript';

export const root = fileURLToPath(new URL('../', import.meta.url));

export function packageDirectories() {
  const { workspaces } = JSON.parse(readFileSync(resolve(root, 'package.json'), 'utf8'));

  return workspaces.filter((path) => path.startsWith('packages/')).map((path) => resolve(root, path));
}

const options = {
  target: ts.ScriptTarget.ES2024,
  module: ts.ModuleKind.NodeNext,
  moduleResolution: ts.ModuleResolutionKind.NodeNext,
  strict: true,
  skipLibCheck: true,
  noEmit: true,
  types: ['node'],
};

/** Exported names of an entry module, sorted, each marked as `value` or `type`. */
export function surfaceOf(entry) {
  const program = ts.createProgram([entry], options);
  const checker = program.getTypeChecker();
  const source = program.getSourceFile(entry);

  if (!source) {
    throw new Error(`Entry not found: ${entry}`);
  }

  const module = checker.getSymbolAtLocation(source);

  if (!module) {
    return {};
  }

  const surface = {};

  for (const symbol of checker.getExportsOfModule(module)) {
    const target = symbol.flags & ts.SymbolFlags.Alias ? checker.getAliasedSymbol(symbol) : symbol;
    const typeOnly = symbol.declarations?.some((declaration) => ts.isTypeOnlyExportDeclaration?.(declaration));

    surface[symbol.name] = !typeOnly && target.flags & ts.SymbolFlags.Value ? 'value' : 'type';
  }

  return Object.fromEntries(Object.entries(surface).sort(([a], [b]) => a.localeCompare(b, 'en')));
}

export function render(name, surface) {
  return JSON.stringify({ package: name, exports: surface }, null, 2) + '\n';
}

/** Human readable differences between a committed and a generated surface. */
export function differences(expected, actual) {
  const lines = [];

  for (const name of new Set([...Object.keys(expected), ...Object.keys(actual)])) {
    if (!(name in actual)) {
      lines.push(`- ${name} (${expected[name]})`);
    } else if (!(name in expected)) {
      lines.push(`+ ${name} (${actual[name]})`);
    } else if (expected[name] !== actual[name]) {
      lines.push(`~ ${name} (${expected[name]} -> ${actual[name]})`);
    }
  }

  return lines.sort((a, b) => a.slice(2).localeCompare(b.slice(2), 'en'));
}

function readCommitted(file) {
  try {
    return JSON.parse(readFileSync(file, 'utf8')).exports ?? {};
  } catch (error) {
    if (error.code === 'ENOENT') {
      return undefined;
    }

    throw error;
  }
}

/** Compares (or, unless `check`, rewrites) the committed surface of each package directory. */
export function publicApi(directories, { check }) {
  const report = [];

  for (const directory of directories) {
    const manifest = JSON.parse(readFileSync(resolve(directory, 'package.json'), 'utf8'));
    const actual = surfaceOf(resolve(directory, 'src/index.ts'));
    const file = resolve(directory, 'public-api.json');
    const committed = readCommitted(file);

    if (!check) {
      writeFileSync(file, render(manifest.name, actual));
      continue;
    }

    if (!committed) {
      report.push(`${basename(directory)}: public-api.json is missing`);
      continue;
    }

    const diff = differences(committed, actual);

    if (diff.length) {
      report.push(`${basename(directory)}:\n  ${diff.join('\n  ')}`);
    }
  }

  return report;
}

if (process.argv[1] && pathToFileURL(resolve(process.argv[1])).href === import.meta.url) {
  const check = process.argv.includes('--check');
  const directories = packageDirectories();
  const report = publicApi(directories, { check });

  if (report.length) {
    console.error(`Public API differs from the committed lists (run npm run public-api:sync after review):\n${report.join('\n')}`);
    process.exitCode = 1;
  } else if (check) {
    console.log(`Public API: ${directories.length} package surfaces match.`);
  } else {
    console.log(`Public API synchronized for ${directories.length} packages.`);
  }
}
