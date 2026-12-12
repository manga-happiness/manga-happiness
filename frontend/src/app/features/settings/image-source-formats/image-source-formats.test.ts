import '@angular/compiler';
import { Injector, runInInjectionContext, signal } from '@angular/core';
import { SIGNAL } from '@angular/core/primitives/signals';
import { TranslateService } from '@ngx-translate/core';
import { readFileSync } from 'node:fs';
import { expect, it } from 'vitest';
import english from '../../../../i18n/en-us.json';
import portuguese from '../../../../i18n/pt-br.json';
import type { ImageConversionFormat, ImageSourceFormat } from '../../../core/api/automation.models.js';
import { Language } from '../../../core/localization/language.js';
import { ImageSourceFormats } from './image-source-formats.js';

interface InputNode {
  applyValueToInputSignal(node: InputNode, value: unknown): void;
}

/** The protected members the template uses, reached for the test. */
interface Filter {
  selected(): readonly ImageSourceFormat[];
  disabled(): boolean;
  options(): { value: ImageSourceFormat; label: string }[];
  select(value: readonly string[] | null): void;
}

function filter(target: ImageConversionFormat | null, locked = false): Filter {
  const injector = Injector.create({
    providers: [
      { provide: Language, useValue: { effective: signal('en-us') } },
      { provide: TranslateService, useValue: { instant: (key: string) => `t:${key}` } },
    ],
  });
  const component = runInInjectionContext(injector, () => new ImageSourceFormats());

  for (const [input, value] of [
    [component.target, target],
    [component.locked, locked],
  ] as const) {
    const node = (input as unknown as Record<symbol, InputNode>)[SIGNAL]!;

    node.applyValueToInputSignal(node, value);
  }

  return component as unknown as Filter;
}

const template = readFileSync(new URL('./image-source-formats.html', import.meta.url), 'utf8');

it('lists the five formats, every one chosen by default', () => {
  const component = filter('JPEG');

  expect(component.options()).toEqual(
    ['JPEG', 'PNG', 'GIF', 'WEBP', 'AVIF'].map((value) => ({ value, label: `t:imageConversion.formats.${value}` })),
  );
  expect(component.selected()).toEqual(['JPEG', 'PNG', 'GIF', 'WEBP', 'AVIF']);
});

it('is disabled with "Não converter" and while its owner locks it', () => {
  expect(filter(null).disabled()).toBe(true);
  expect(filter('JPEG').disabled()).toBe(false);
  expect(filter('WEBP').disabled()).toBe(false);
  expect(filter('PNG').disabled()).toBe(false);
  expect(filter('PNG', true).disabled()).toBe(true);
});

it('keeps the choice in the order of the list, empty included', () => {
  const component = filter('WEBP');

  component.select(['AVIF', 'JPEG']);
  expect(component.selected()).toEqual(['JPEG', 'AVIF']);
  component.select(null);
  expect(component.selected()).toEqual([]);
});

it('is one Optimus multiselect labelled "Converter só de", with no select-all shortcut', () => {
  expect(template.match(/<p-multiselect\b/g)).toHaveLength(1);
  expect(template).toContain("{{ 'imageConversion.sourceFormats' | translate }}");
  expect(template).toContain('[ariaLabelledBy]="fieldId() + \'-label\'"');
  expect(template).toContain('[disabled]="disabled()"');
  expect(template).toContain('[showToggleAll]="false"');
  expect(portuguese['imageConversion.sourceFormats']).toBe('Converter só de');
  expect(english['imageConversion.sourceFormats']).toBe('Convert only from');

  for (const catalog of [english, portuguese]) {
    expect(
      ['JPEG', 'PNG', 'GIF', 'WEBP', 'AVIF'].map((format) => catalog[`imageConversion.formats.${format}` as keyof typeof catalog]),
    ).toEqual(['JPEG', 'PNG', 'GIF', 'WebP', 'AVIF']);
  }
});
