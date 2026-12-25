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
