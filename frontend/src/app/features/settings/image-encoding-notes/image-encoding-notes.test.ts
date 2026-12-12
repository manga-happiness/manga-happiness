import '@angular/compiler';
import { Injector, runInInjectionContext } from '@angular/core';
import { SIGNAL } from '@angular/core/primitives/signals';
import { readFileSync } from 'node:fs';
import { expect, it } from 'vitest';
import english from '../../../../i18n/en-us.json';
import portuguese from '../../../../i18n/pt-br.json';
import { IMAGE_CONVERSION_QUALITY, WEBP_MAX_DIMENSION } from '../../../core/api/automation.models.js';
import type { ImageConversionFormat } from '../../../core/api/automation.models.js';
import { ImageEncodingNotes } from './image-encoding-notes.js';

interface InputNode {
  applyValueToInputSignal(node: InputNode, value: unknown): void;
}

/** What the notes show, as the template binds them to [format]. */
interface Shown {
  qualityHelp(): boolean;
  recommendation(): string | null;
  webp(): boolean;
  png(): boolean;
}

function notesFor(format: ImageConversionFormat | null): Shown {
  const notes = runInInjectionContext(Injector.create({ providers: [] }), () => new ImageEncodingNotes());
  const node = (notes.format as unknown as Record<symbol, InputNode>)[SIGNAL]!;

  node.applyValueToInputSignal(node, format);

  return notes as unknown as Shown;
}

const shown = (format: ImageConversionFormat | null) => {
  const notes = notesFor(format);

  return { help: notes.qualityHelp(), recommendation: notes.recommendation(), webp: notes.webp(), png: notes.png() };
};

const template = readFileSync(new URL('./image-encoding-notes.html', import.meta.url), 'utf8');

it('shares quality 100 and the WebP size limit between every screen', () => {
  expect(IMAGE_CONVERSION_QUALITY).toEqual({ min: 1, max: 100, default: 100 });
  expect(WEBP_MAX_DIMENSION).toBe(16383);
});

it('shows the recommendation of each target, the WebP notice only with WebP and the PNG notice only with PNG', () => {
  expect(shown(null)).toEqual({ help: true, recommendation: null, webp: false, png: false });
  expect(shown('JPEG')).toEqual({ help: true, recommendation: 'imageConversion.recommendations.JPEG', webp: false, png: false });
  expect(shown('WEBP')).toEqual({ help: true, recommendation: 'imageConversion.recommendations.WEBP', webp: true, png: false });
  // PNG takes no quality: its explanation is hidden.
  expect(shown('PNG')).toEqual({ help: false, recommendation: 'imageConversion.recommendations.PNG', webp: false, png: true });
});

it('renders every note as text, each behind its own condition', () => {
  expect(template).toMatch(
    /@if \(qualityHelp\(\)\) \{\s*<small \[id\]="helpId\(\)"[^>]*>\{\{ 'imageConversion\.qualityHelp' \| translate \}\}<\/small>/,
  );
  expect(template).toMatch(/@if \(recommendation\(\); as recommendation\) \{\s*<p [^>]*>\{\{ recommendation \| translate \}\}<\/p>/);

  const webp = template.indexOf('@if (webp()) {');
  const png = template.indexOf('@if (png()) {');

  expect(webp).toBeGreaterThan(0);
  expect(png).toBeGreaterThan(webp);
  expect(template.slice(webp, png)).toMatch(/<p class="notice warning[^"]*" role="note"/);
  expect(template.slice(webp, png)).toContain("'imageConversion.webpLimit' | translate: { limit: (webpLimit | uiNumber) }");
  expect(template.slice(png)).toMatch(
    /<p class="notice warning[^"]*" role="note"[^>]*>\{\{ 'imageConversion\.pngGrowth' \| translate \}\}/,
  );
  expect(template).not.toMatch(/innerHTML/i);
});

it('has complete texts in both languages, with the limit as the only parameter of the WebP notice', () => {
  expect(portuguese['imageConversion.qualityHelp']).toBe(
    '100 preserva o máximo de qualidade. Valores menores economizam espaço, com perda que não pode ser desfeita depois.',
  );
  expect(portuguese['imageConversion.webpLimit']).toBe(
    'Imagens com mais de {{limit}} px de largura ou altura não cabem no WebP e são salvas em JPEG. Páginas que já são JPEG podem ficar maiores em WebP com qualidade alta.',
  );
  expect(english['imageConversion.qualityHelp']).toMatch(/^100 /);
  expect(portuguese['imageConversion.recommendations.JPEG']).toContain('mais compatível');
  expect(portuguese['imageConversion.recommendations.JPEG']).toContain('clientes externos');
  expect(english['imageConversion.recommendations.JPEG']).toContain('most compatible');
  expect(portuguese['imageConversion.recommendations.WEBP']).toContain('leitor web');
  expect(english['imageConversion.recommendations.WEBP']).toContain('web reader');
  expect(portuguese['imageConversion.recommendations.PNG']).toContain('não tem perda');
  expect(portuguese['imageConversion.recommendations.PNG']).toContain('WebP nem AVIF');
  expect(english['imageConversion.recommendations.PNG']).toContain('lossless');
  expect(portuguese['imageConversion.pngGrowth']).toContain('só aumenta o tamanho');
  expect(english['imageConversion.pngGrowth']).toContain('only increases the size');

  for (const catalog of [english, portuguese]) {
    expect(catalog['imageConversion.webpLimit'].match(/\{\{\s*\w+\s*\}\}/g)).toEqual(['{{limit}}']);

    for (const key of ['JPEG', 'WEBP', 'PNG'].map((format) => `imageConversion.recommendations.${format}`)) {
      expect(catalog[key as keyof typeof catalog]).not.toMatch(/\{\{/);
    }
  }
});
