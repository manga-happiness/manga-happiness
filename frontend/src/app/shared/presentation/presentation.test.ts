import '@angular/compiler';
import { Injector } from '@angular/core';
import { TranslateService, provideTranslateService } from '@ngx-translate/core';
import { describe, expect, it } from 'vitest';
import english from '../../../i18n/en-us.json';
import portuguese from '../../../i18n/pt-br.json';
import { Language } from '../../core/localization/language.js';
import { interventionEndLabel, interventionEndText } from './intervention-end.js';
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

describe('verification end reasons', () => {
  it('explains every reason in both languages, never as a cancellation for an internal failure', () => {
    const reasons = [
      'RESOLVED',
      'EXPIRED',
      'NO_LONGER_NEEDED',
      'CANCELLED',
      'BROWSER_LOST',
      'BROWSER_FAILED',
      'SERVER_BLOCKED',
      'RUNNER_STOPPED',
    ];

    for (const reason of reasons) {
      for (const catalog of [english, portuguese] as Record<string, string>[]) {
        expect(catalog[interventionEndText(reason)], reason).toBeTruthy();
        expect(catalog[interventionEndLabel(reason, 'CANCELLED')], reason).toBeTruthy();
      }
    }

    expect(interventionEndLabel('BROWSER_FAILED', 'CANCELLED')).toBe('interventions.endLabel.BROWSER_FAILED');
    expect(interventionEndLabel('SERVER_BLOCKED', 'CANCELLED')).not.toBe(statusLabel('CANCELLED'));
    expect((english as Record<string, string>)[interventionEndText('SERVER_BLOCKED')]).toMatch(
      /refuses the server's requests.*does not help/,
    );
    // Verifications that ended before the reason existed keep the generic sentence and their state.
    expect(interventionEndText(undefined)).toBe('interventions.text09');
    expect(interventionEndLabel(null, 'EXPIRED')).toBe(statusLabel('EXPIRED'));
  });
});
