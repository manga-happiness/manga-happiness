import type { RequestLanguage } from '../models/identity/request-language.js';

/** What catalogues call a source of no single language; the words are also well-formed language tags. */
const NO_SINGLE_LANGUAGE = new Set(['all', 'mul', 'und', 'zxx']);
const MAX_TAG_LENGTH = 35;

/** The language a browser opens in for a source of [language], or undefined to keep the browser's own. */
export function browserLanguage(language: string): string | undefined {
  try {
    const tag = Intl.getCanonicalLocales(language)[0];
    const code = tag && new Intl.Locale(tag).language;

    return code && /^[a-z]{2,3}$/.test(code) && !NO_SINGLE_LANGUAGE.has(code) && tag.length <= MAX_TAG_LENGTH ? tag : undefined;
  } catch {
    return undefined;
  }
}

/** The languages a Chrome in [tag] asks sites for, most wanted first: the language, then English. */
export function acceptedLanguages(tag: string): string[] {
  const code = new Intl.Locale(tag).language;

  return [...new Set([...(tag === 'en' ? [] : [tag, code]), 'en-US', 'en'])];
}

/** The `Accept-Language` a Chrome sends for [languages], in the order it wants them. */
export function acceptLanguage(languages: readonly string[]): string {
  return languages.map((language, index) => (index ? `${language};q=${Math.max(1, 10 - index) / 10}` : language)).join(',');
}

/**
 * The `Accept-Language` of the requests of a source of [language], the same its browsers send: a site can compare
 * both. A source of no single language chooses its own, and its other requests ask for English as the browser does.
 */
export function requestLanguage(language: string): RequestLanguage {
  const tag = browserLanguage(language);

  return { header: acceptLanguage(acceptedLanguages(tag ?? 'en')), replaces: tag !== undefined };
}
