import { decodeHTML, decodeHTMLAttribute } from 'entities';
import { ELEMENT_NODE, parse, TEXT_NODE } from 'ultrahtml';
import { matches, querySelectorAll } from 'ultrahtml/selector';
import type { HtmlElement } from './html-element.js';
import type { HtmlNode } from './html-node.js';

const SKIPPED = new Set(['script', 'style', 'template', 'noscript']);
const BLOCK = new Set([
  'address',
  'article',
  'aside',
  'blockquote',
  'br',
  'dd',
  'div',
  'dl',
  'dt',
  'figure',
  'footer',
  'form',
  'h1',
  'h2',
  'h3',
  'h4',
  'h5',
  'h6',
  'header',
  'hr',
  'li',
  'main',
  'nav',
  'ol',
  'option',
  'p',
  'section',
  'table',
  'td',
  'th',
  'tr',
  'ul',
]);

const isElement = (node: HtmlNode | undefined): node is HtmlElement => node?.type === ELEMENT_NODE;

/** Parse markup as inert data with ultrahtml; nothing runs and nothing is fetched. */
export function parseHtml(markup: string): HtmlNode {
  return parse(markup) as HtmlNode;
}

interface SelectorStep {
  combinator: ' ' | '>';
  compound: string;
}

/**
 * Split selector groups into compound steps joined by descendant or child combinators. ultrahtml
 * 1.7.0 matches a single combinator correctly but not chains such as `div table tr`, so each
 * compound goes to ultrahtml on its own and the chain is applied here.
 */
function selectorGroups(selector: string): SelectorStep[][] {
  const groups: SelectorStep[][] = [];
  let steps: SelectorStep[] = [];
  let buffer = '';
  let pending: SelectorStep['combinator'] | undefined;
  let depth = 0;
  let quote = '';
  const invalid = () => new SyntaxError(`Unsupported HTML selector: ${selector}`);
  const flush = () => {
    if (!buffer) return;
    steps.push({ combinator: pending ?? ' ', compound: buffer });
    buffer = '';
    pending = undefined;
  };
  const endGroup = () => {
    flush();

    if (!steps.length || pending === '>') throw invalid();
    groups.push(steps);
    steps = [];
    pending = undefined;
  };

  for (const character of selector) {
    if (quote) {
      buffer += character;

      if (character === quote) quote = '';
      continue;
    }

    if (character === '"' || character === "'") quote = character;
    else if (character === '[' || character === '(') depth++;
    else if (character === ']' || character === ')') depth--;
    else if (depth === 0 && /\s/.test(character)) {
      flush();

      if (steps.length) pending ??= ' ';
      continue;
    } else if (depth === 0 && character === '>') {
      flush();
      pending = '>';
      continue;
    } else if (depth === 0 && character === ',') {
      endGroup();
      continue;
    } else if (depth === 0 && (character === '+' || character === '~')) {
      throw invalid();
    }

    if (depth < 0) throw invalid();
    buffer += character;
  }

  if (quote || depth) throw invalid();
  endGroup();

  return groups;
}

const documentOrder = (elements: Iterable<HtmlElement>) =>
  [...new Set(elements)].sort((a, b) => (a.loc?.[0]?.start ?? 0) - (b.loc?.[0]?.start ?? 0));

/** Elements matching a CSS selector below `scope` (never `scope` itself), in document order. */
export function selectAll(scope: HtmlNode, selector: string): HtmlElement[] {
  const found: HtmlElement[] = [];

  for (const steps of selectorGroups(selector)) {
    let current: HtmlNode[] = [scope];

    for (const { combinator, compound } of steps) {
      const next: HtmlElement[] = [];

      for (const node of current) {
        if (combinator === '>') {
          for (const child of (node.children ?? []) as HtmlNode[]) if (isElement(child) && matches(child, compound)) next.push(child);
        } else {
          for (const element of querySelectorAll(node, compound)) if (isElement(element) && element !== node) next.push(element);
        }
      }

      current = documentOrder(next);
    }

    found.push(...(current as HtmlElement[]));
  }

  return documentOrder(found);
}

/** First element, in document order, matching a CSS selector below `scope`. */
export function selectFirst(scope: HtmlNode, selector: string): HtmlElement | undefined {
  return selectAll(scope, selector)[0];
}

/** Decoded attribute value, or undefined when the attribute is absent. */
export function htmlAttribute(element: HtmlElement | undefined, name: string): string | undefined {
  const value = element?.attributes[name];

  return value === undefined ? undefined : decodeHTMLAttribute(value);
}

/**
 * Decoded visible text with collapsed whitespace, like Jsoup `text()`: block elements are separated
 * by a space, while scripts, styles, comments and doctypes are ignored.
 */
export function htmlText(node: HtmlNode | undefined): string {
  if (!node) return '';
  const parts: string[] = [];
  const visit = (value: HtmlNode) => {
    if (value.type === TEXT_NODE) {
      parts.push(decodeHTML(value.value));

      return;
    }

    const name = isElement(value) ? value.name.toLowerCase() : '';

    if (SKIPPED.has(name) || !Array.isArray(value.children)) return;
    if (BLOCK.has(name)) parts.push(' ');
    (value.children as HtmlNode[]).forEach(visit);

    if (BLOCK.has(name)) parts.push(' ');
  };

  visit(node);

  return parts.join('').replace(/\s+/g, ' ').trim();
}
