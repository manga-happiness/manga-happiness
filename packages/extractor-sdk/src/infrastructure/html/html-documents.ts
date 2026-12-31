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

/** A tag (closing slash, name, self-closing slash), comment or doctype, as ultrahtml 1.7.0 recognizes them. */
const MARKUP = /<(\/?)([a-z][a-z0-9:-]*)(?:\s[^>]*?)?((?:\s*\/)?)>|<!--[\s\S]*?-->|<![\s\S]*?>/i;
/** Elements whose content ultrahtml keeps as text. */
const RAW = new Set(['script', 'style']);
const LEADING_COMMENT = '<!---->';
/** A closing tag nothing opens: ultrahtml ends the text before it and ignores it. */
const TEXT_END = '</mh-text-end>';

/** ultrahtml drops the text right before a comment or doctype, so each such text gets a `TEXT_END`. */
function endTextBeforeComments(markup: string): string {
  if (!markup.includes('<!')) return markup;
  const parts: string[] = [];
  let raw: string | undefined;
  let copied = 0;
  let end = 0;

  for (const match of markup.matchAll(new RegExp(MARKUP, 'gi'))) {
    const [token, closing, name, selfClosing] = match;

    if (raw) {
      if (closing && name === raw) raw = undefined;
    } else if (name) {
      if (!closing && !selfClosing && RAW.has(name)) raw = name;
    } else if (match.index > end) {
      parts.push(markup.slice(copied, match.index), TEXT_END);
      copied = match.index;
    }

    end = match.index + token.length;
  }

  return parts.join('') + markup.slice(copied);
}

/**
 * Parse markup as inert data with ultrahtml; nothing runs and nothing is fetched. Text before a comment is kept, and a
 * closing tag that was never opened is ignored, as browsers do. ultrahtml fails when such a tag is the first one, because
 * it compares it with the node before it, so that markup gets an empty comment to compare with, removed from the result.
 * The positions of the nodes (`loc`) follow the document order but are not offsets of `markup`.
 */
export function parseHtml(markup: string): HtmlNode {
  const prepared = endTextBeforeComments(markup);

  if (!MARKUP.exec(prepared)?.[1]) return parse(prepared) as HtmlNode;
  const root = parse(LEADING_COMMENT + prepared) as HtmlNode;

  (root.children as HtmlNode[]).shift();

  return root;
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
