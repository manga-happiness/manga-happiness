import '@angular/compiler';
import { Injector } from '@angular/core';
import { TranslateService, provideTranslateService } from '@ngx-translate/core';
import { describe, expect, it } from 'vitest';
import english from '../../../i18n/en-us.json';
import portuguese from '../../../i18n/pt-br.json';
import { Language } from '../../core/localization/language.js';
import { SourceText, sourceMetadata } from './source-text.js';
import { statusLabel } from './status-label.js';
import { UiDate } from './ui-date.js';
import { UiNumber } from './ui-number.js';

describe('reactive presentation', () => {
  it('follows the interface locale and keeps editorial source content', () => {
    let locale = 'en-US';
    const injector = Injector.create({
      providers: [
        UiNumber,
        UiDate,
        SourceText,
        provideTranslateService({ fallbackLang: 'en-us' }),
        { provide: Language, useValue: { locale: () => locale } },
      ],
    });
    const translate = injector.get(TranslateService);

    translate.setTranslation('en-us', english);
    translate.setTranslation('pt-br', portuguese);
    translate.use('en-us');
    const number = injector.get(UiNumber);
    const date = injector.get(UiDate);
    const metadata = injector.get(SourceText);
    const definition = {
      id: 'sortBy',
      label: 'Ordem',
      type: 'select',
      choices: [],
      defaultValue: 'popular',
    };

    expect(number.transform(1234)).toBe('1,234');
    expect(date.transform('2026-11-22')).toBe('11/22/2026');
    expect(date.transform('not a date')).toBe('not a date');
    expect(metadata.transform(definition, 'pt.toonlivre')).toBe('Order');
    expect(
      metadata.transform(definition, 'pt.toonlivre', 'choice', {
        value: 'dynamic',
        label: 'Conteúdo original',
      }),
    ).toBe('Conteúdo original');
    expect(translate.instant(statusLabel('QUEUED'))).toBe(english['statuses.QUEUED']);
    expect(statusLabel('UNRECOGNIZED')).toBe('statuses.unknown');
    locale = 'pt-BR';
    translate.use('pt-br');
    expect(number.transform(1234)).toBe('1.234');
    expect(date.transform(Date.UTC(2026, 10, 22))).toBe('22/11/2026');
    expect(metadata.transform(definition, 'pt.toonlivre')).toBe('Ordem');
    injector.destroy();
  });

  it('provides both translations for the static metadata of the initial sources', () => {
    for (const known of Object.values(sourceMetadata)) {
      for (const definition of Object.values(known)) {
        for (const key of [definition.label, definition.description, ...Object.values(definition.choices ?? {})].filter(
          (value): value is string => !!value,
        )) {
          expect(english[key as keyof typeof english]).toBeTruthy();
          expect(portuguese[key as keyof typeof portuguese]).toBeTruthy();
        }
      }
    }
  });
});
