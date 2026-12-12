import '@angular/compiler';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { DOCUMENT } from '@angular/common';
import { Injector } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { TranslateService } from '@ngx-translate/core';
import { Subject } from 'rxjs';
import { BROWSER_LANGUAGES, LANGUAGE_TIMEOUT, Language, resolveLanguage, browserLanguages } from './language.js';

afterEach(() => vi.useRealTimers());

describe('language precedence', () => {
  it('uses the first supported browser preference, variants and default', () => {
    expect(browserLanguages({ language: 'pt-BR' })).toEqual(['pt-BR']);
    expect(browserLanguages({ languages: [], language: 'en-US' })).toEqual(['en-US']);
    expect(browserLanguages({})).toEqual([]);
    expect(resolveLanguage('auto', ['fr-FR', 'EN-gb', 'pt-BR'])).toBe('en-us');
    expect(resolveLanguage('auto', ['PT_pt'])).toBe('pt-br');
    expect(resolveLanguage('auto', ['pt'])).toBe('pt-br');
    expect(resolveLanguage('auto', ['en'])).toBe('en-us');
    expect(resolveLanguage('auto', ['es-ES'])).toBe('en-us');
    expect(resolveLanguage('auto', [])).toBe('en-us');
    expect(resolveLanguage('en-us', ['pt-BR'])).toBe('en-us');
    expect(resolveLanguage('pt-br', ['en-US'])).toBe('pt-br');
  });
});

function setup() {
  let languages = ['pt-BR'];
  const get = vi.fn(() => new Subject<unknown>());
  const put = vi.fn(() => new Subject<unknown>());
  const translate = { setTranslation: vi.fn(), setFallbackLang: vi.fn(), use: vi.fn() };
  const target = new EventTarget();
  const document = { documentElement: { lang: '' }, defaultView: target };
  const injector = Injector.create({
    providers: [
      Language,
      { provide: HttpClient, useValue: { get, put } },
      { provide: TranslateService, useValue: translate },
      { provide: DOCUMENT, useValue: document },
      { provide: BROWSER_LANGUAGES, useValue: () => languages },
      { provide: LANGUAGE_TIMEOUT, useValue: 50 },
    ],
  });
  const service = injector.get(Language);

  return {
    service,
    get,
    put,
    translate,
    document,
    target,
    cleanup: () => injector.destroy(),
    setLanguages: (value: string[]) => {
      languages = value;
    },
  };
}

it('loads a manual server preference once and never writes detection', async () => {
  const f = setup();
  const first = f.service.initialize();

  expect(f.service.initialize()).toBe(first);
  f.get.mock.results[0]!.value.next({ language: 'en-us' });
  await first;
  expect(f.service.preference()).toBe('en-us');
  expect(f.document.documentElement.lang).toBe('en-US');
  expect(f.put).not.toHaveBeenCalled();
  f.target.dispatchEvent(new Event('languagechange'));
  expect(f.service.effective()).toBe('en-us');
  f.cleanup();
});

it('follows a saved manual preference and returns to the browser when automatic is saved', () => {
  const f = setup();

  f.service.confirm('en-us');
  expect(f.service.preference()).toBe('en-us');
  expect(f.service.effective()).toBe('en-us');
  f.target.dispatchEvent(new Event('languagechange'));
  expect(f.service.effective()).toBe('en-us');
  f.service.confirm('auto');
  f.setLanguages(['en-GB']);
  f.target.dispatchEvent(new Event('languagechange'));
  expect(f.service.effective()).toBe('en-us');
  expect(f.put).not.toHaveBeenCalled();
  f.cleanup();
  f.setLanguages(['pt-BR']);
  f.target.dispatchEvent(new Event('languagechange'));
  expect(f.service.effective()).toBe('en-us');
});

it('times out startup without writing provisional preference and recovers through retry', async () => {
  vi.useFakeTimers();
  const f = setup();
  const first = f.service.initialize();

  await vi.advanceTimersByTimeAsync(51);
  await first;
  expect(f.service.loadError()).toBe(true);
  expect(f.service.effective()).toBe('pt-br');
  expect(f.put).not.toHaveBeenCalled();
  const retry = f.service.initialize();

  f.get.mock.results[1]!.value.next({ language: 'en-us' });
  await retry;
  expect(f.service.loadError()).toBe(false);
  expect(f.service.effective()).toBe('en-us');
});

it('reads the signed-in user preference, follows a saved one and forgets it when the session ends', async () => {
  const f = setup();
  const loading = f.service.initialize();

  expect(f.get).toHaveBeenCalledWith('api/me/language');
  f.get.mock.results[0]!.value.next({ language: 'en-us' });
  await loading;
  f.service.confirm('pt-br');
  expect(f.service.effective()).toBe('pt-br');
  f.setLanguages(['en-US']);
  f.service.reset();
  expect(f.service.preference()).toBe('auto');
  expect(f.service.effective()).toBe('en-us');
  expect(f.put).not.toHaveBeenCalled();
  f.cleanup();
});
