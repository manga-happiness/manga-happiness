const APOSTROPHES = /[\u2018\u2019\u201A\u201B\u2032\u2035\u02B9\u02BB-\u02BF\u02C8\u0060\u00B4]/gu;
const QUOTES = /[\u201C-\u201F\u2033\u2036\u00AB\u00BB]/gu;
const DASHES = /[\u2010-\u2015\u2212\uFE58\uFE63]/gu;

/**
 * A work name as the server compares it: without case or accents and with typographic apostrophes,
 * quotes and dashes as their ASCII forms. The server decides; this only tells the person sooner.
 */
export function foldedTitle(value: string): string {
  return value
    .normalize('NFKD')
    .replace(/\p{M}+/gu, '')
    .replace(APOSTROPHES, "'")
    .replace(QUOTES, '"')
    .replace(DASHES, '-')
    .toLowerCase();
}

/** Whether a work with [title] and [alternatives] has the text of [query] in any of its names. */
export function matchesAnyTitle(query: string, title: string, alternatives: readonly string[] = []): boolean {
  const text = foldedTitle(query.trim());

  return [title, ...alternatives].some((name) => foldedTitle(name).includes(text));
}
