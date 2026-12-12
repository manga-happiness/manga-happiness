import { readdir, readFile } from 'node:fs/promises';
import { fileURLToPath, pathToFileURL } from 'node:url';

export function flattenCatalog(value, prefix = '', result = {}) {
  if (!value || typeof value !== 'object' || Array.isArray(value)) {
    throw new Error(`Invalid catalog object: ${prefix}`);
  }

  for (const [key, entry] of Object.entries(value)) {
    const path = prefix ? `${prefix}.${key}` : key;

    if (typeof entry === 'string') {
      if (!entry.trim()) {
        throw new Error(`Empty translation: ${path}`);
      }

      result[path] = entry;
    } else {
      flattenCatalog(entry, path, result);
    }
  }

  return result;
}

export function validateCatalogs(english, portuguese) {
  const en = flattenCatalog(english);
  const pt = flattenCatalog(portuguese);

  if (JSON.stringify(Object.keys(en).sort()) !== JSON.stringify(Object.keys(pt).sort())) {
    throw new Error('Translation keys differ');
  }

  const parameters = (text) => [...new Set([...text.matchAll(/{{\s*([\w.]+)\s*}}/g)].map((m) => m[1]))].sort();

  for (const key of Object.keys(en)) {
    if (JSON.stringify(parameters(en[key])) !== JSON.stringify(parameters(pt[key]))) {
      throw new Error(`Translation parameters differ: ${key}`);
    }
  }

  return Object.keys(en).length;
}

/** Literal keys passed to the translate pipe or to `translate.instant/get/stream`. */
const keyUses = [/'([a-z][A-Za-z0-9_-]*(?:\.[A-Za-z0-9_-]+)+)'\s*\|\s*translate\b/g, /\btranslate\.(?:instant|get|stream)\(\s*'([^']+)'/g];

/** The literal translation keys used by [sources] (`{ path: text }`) that [catalog] lacks, with where they are used. */
export function missingTranslationKeys(sources, catalog) {
  const known = new Set(Object.keys(flattenCatalog(catalog)));
  const missing = [];

  for (const [path, text] of Object.entries(sources)) {
    for (const pattern of keyUses) {
      for (const [, key] of text.matchAll(pattern)) {
        if (!known.has(key)) missing.push(`${key} (${path})`);
      }
    }
  }

  return missing;
}

const properNames = new Set(['Manga', 'Happiness', 'Manga Happiness', 'MANGA HAPPINESS · v0.1', 'px', 'CBZ', 'User-Agent']);

export function requiresTranslation(text) {
  const value = text.replace(/\s+/g, ' ').trim();

  return /\p{L}/u.test(value) && !properNames.has(value);
}

// Dynamic API/editorial values are expressions, never exempted by matching prose.
export const localizationPlugin = {
  rules: {
    'translated-text': {
      meta: {
        type: 'problem',
        schema: [],
        messages: {
          translate: 'Use ngx-translate with pt-br and en-us catalogs for interface text.',
        },
      },
      create(context) {
        const services = context.sourceCode.parserServices;
        const report = (node, value) => {
          if (requiresTranslation(value)) {
            context.report({
              loc: services.convertNodeSourceSpanToLoc(node.sourceSpan),
              messageId: 'translate',
            });
          }
        };

        return {
          Text(node) {
            report(node, node.value);
          },
          BoundText(node) {
            for (const text of node.value.ast.strings ?? []) {
              report(node, text);
            }
          },
          TextAttribute(node) {
            if (['label', 'title', 'placeholder', 'alt', 'aria-label', 'aria-description'].includes(node.name)) {
              report(node, node.value);
            }
          },
        };
      },
    },
  },
};

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const directory = new URL('../frontend/src/i18n/', import.meta.url);
  const load = async (locale) => JSON.parse(await readFile(new URL(`${locale}.json`, directory), 'utf8'));
  const english = await load('en-us');
  const count = validateCatalogs(english, await load('pt-br'));
  const application = new URL('../frontend/src/app/', import.meta.url);
  const sources = {};

  for (const entry of await readdir(application, { recursive: true, withFileTypes: true })) {
    if (entry.isFile() && /\.(?:html|ts)$/.test(entry.name) && !/\.(?:spec|test)\.ts$/.test(entry.name)) {
      const file = `${entry.parentPath}/${entry.name}`;

      sources[file] = await readFile(file, 'utf8');
    }
  }

  const missing = missingTranslationKeys(sources, english);

  if (missing.length > 0) {
    throw new Error(['Translation keys used but not in the catalogs:', ...missing].join('\n'));
  }

  console.log(`Validated ${count} translation keys (${fileURLToPath(directory)}).`);
}
