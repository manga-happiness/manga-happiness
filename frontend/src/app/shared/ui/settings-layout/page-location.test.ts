import '@angular/compiler';
import { convertToParamMap } from '@angular/router';
import { expect, it } from 'vitest';
import { resolvePageLocation, type PageCatalog } from './page-location.js';

const catalog: PageCatalog = {
  groups: [
    { label: 'a', pages: ['first', 'second'] },
    { label: 'b', pages: ['third'] },
  ],
  defaultPage: 'first',
  fragments: { second: ['inner'] },
  kept: { third: ['item', 'notice'] },
};
const locate = (params: Record<string, string> = {}, fragment: string | null = null) =>
  resolvePageLocation(catalog, convertToParamMap(params), fragment);

it('opens the default page when the address names nothing or an unknown page', () => {
  expect(locate()).toEqual({ page: 'first', fragment: undefined, normalize: false });
  expect(locate({ page: 'missing' })).toEqual({ page: 'first', fragment: undefined, normalize: true });
});

it('opens the explicit page, drops unknown parameters and keeps only its own sections', () => {
  expect(locate({ page: 'third', tab: 'old' })).toEqual({ page: 'third', fragment: undefined, normalize: true });
  expect(locate({ page: 'second' }, 'inner')).toEqual({ page: 'second', fragment: 'inner', normalize: false });
  expect(locate({ page: 'first' }, 'inner').fragment).toBeUndefined();
});

it('ignores tab and section parameters and opens the default page', () => {
  expect(locate({ tab: 'second' })).toEqual({ page: 'first', fragment: undefined, normalize: true });
  expect(locate({ tab: 'second', section: 'inner' })).toEqual({ page: 'first', fragment: undefined, normalize: true });
});

it('keeps the parameters a page declares and drops the others', () => {
  expect(locate({ page: 'third', item: '7' })).toEqual({ page: 'third', fragment: undefined, normalize: false, kept: { item: '7' } });
  expect(locate({ page: 'third', notice: 'done', tab: 'other' })).toEqual({
    page: 'third',
    fragment: undefined,
    normalize: true,
    kept: { notice: 'done' },
  });
  expect(locate({ page: 'first', item: '7' })).toEqual({ page: 'first', fragment: undefined, normalize: true });
});

it('keeps the scroll when a page changes and moves it only to open a linked section', async () => {
  const { readFileSync } = await import('node:fs');
  const layout = readFileSync(new URL('./settings-layout.ts', import.meta.url), 'utf8');

  expect(layout).toContain('target?.focus({ preventScroll: true });');
  expect(layout).toContain("target?.scrollIntoView({ block: section ? 'start' : 'nearest' });");
});
