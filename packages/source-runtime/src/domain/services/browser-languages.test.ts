import { describe, expect, it } from 'vitest';
import { acceptedLanguages, browserLanguage } from './browser-languages.js';

describe('browser languages', () => {
  it('opens in the language of the source', () => {
    expect(browserLanguage('pt-BR')).toBe('pt-BR');
    expect(browserLanguage('pt-br')).toBe('pt-BR');
    expect(browserLanguage('es-419')).toBe('es-419');
    expect(browserLanguage('ja')).toBe('ja');
  });

  it.each(['all', 'multi', 'mul', 'und', '', 'other languages', 'pt_BR'])('keeps the language of the browser for %j', (language) => {
    expect(browserLanguage(language)).toBeUndefined();
  });

  it('falls back to English, as a Chrome in that language', () => {
    expect(acceptedLanguages('pt-BR')).toEqual(['pt-BR', 'pt', 'en-US', 'en']);
    expect(acceptedLanguages('ja')).toEqual(['ja', 'en-US', 'en']);
    expect(acceptedLanguages('en')).toEqual(['en-US', 'en']);
    expect(acceptedLanguages('en-GB')).toEqual(['en-GB', 'en', 'en-US']);
  });
});
