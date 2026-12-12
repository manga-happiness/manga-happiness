import '@angular/compiler';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Injector, runInInjectionContext } from '@angular/core';
import { TranslateService } from '@ngx-translate/core';
import { readFileSync } from 'node:fs';
import { of, throwError } from 'rxjs';
import { expect, it, vi } from 'vitest';
import english from '../../../../i18n/en-us.json';
import portuguese from '../../../../i18n/pt-br.json';
import { DownloadsApi } from '../../../core/api/downloads-api.js';
import type { DownloadSettings } from '../../../core/api/downloads.models.js';
import type { ImageConversionFormat, ImageSourceFormat } from '../../../core/api/automation.models.js';
import { PageForm } from '../../../shared/ui/page-form.js';
import { settingsPageFormProviders } from '../data-access/page-settings-form.js';
import { DownloadOutputSettings } from './download-output-settings.js';

/** The protected members the template uses, reached for the test. */
interface Page {
  loaded(): boolean;
  form(): Omit<DownloadSettings, 'imageQuality'> & { imageQuality: number | null };
  imageFormats(): { value: ImageConversionFormat | null; label: string }[];
  qualityValid(): boolean;
  qualityDisabled(): boolean;
  imageFormat(value: ImageConversionFormat | null): void;
  sourceFormats(value: readonly ImageSourceFormat[]): void;
  imageQuality(value: number | null): void;
}

const settings = (patch: Partial<DownloadSettings> = {}): DownloadSettings => ({
  maxSources: 2,
  maxPages: 4,
  splitTargetHeightPx: 4096,
  saveAsCbz: true,
  splitTallImages: true,
  imageFormat: null,
  imageQuality: 100,
  sourceFormats: ['AVIF', 'GIF', 'JPEG', 'PNG', 'WEBP'],
  ...patch,
});

const read = (path: string) => readFileSync(new URL(path, import.meta.url), 'utf8');
const template = read('./download-output-settings.html');

function open(initial: DownloadSettings = settings()) {
  const downloads = {
    settings: vi.fn(async () => initial),
  };
  const put = vi.fn((_path: string, value: { output: DownloadSettings }) => of(value));
  const injector = Injector.create({
    providers: [
      ...settingsPageFormProviders,
      { provide: HttpClient, useValue: { put } },
      { provide: DownloadsApi, useValue: downloads },
      {
        provide: TranslateService,
        useValue: { stream: (keys: string[]) => of(Object.fromEntries(keys.map((key) => [key, `t:${key}`]))) },
      },
    ],
  });
  const page = runInInjectionContext(injector, () => new DownloadOutputSettings()) as unknown as Page;

  return { page, put, form: injector.get(PageForm) };
}

/** Opens the download settings once the settings arrived. */
async function loaded() {
  const opened = open();

  await vi.waitFor(() => expect(opened.page.loaded()).toBe(true));

  return opened;
}

/** The markup of the "Como salvar" section of the general form. */
function saving() {
  const start = template.indexOf('[heading]="\'settings.text11\' | translate"');
  const end = template.indexOf('</app-settings-section>', start);

  expect(start).toBeGreaterThanOrEqual(0);

  return template.slice(start, end);
}

it('Default values: no conversion, quality 100 and every format in the filter, both disabled, with the help and no WebP notice', async () => {
  const { page } = open();

  expect(page.form()).toMatchObject({ imageFormat: null, imageQuality: 100, sourceFormats: ['JPEG', 'PNG', 'GIF', 'WEBP', 'AVIF'] });

  const { page: ready } = await loaded();

  expect(ready.form()).toMatchObject({ imageFormat: null, imageQuality: 100 });
  expect(ready.form().sourceFormats).toHaveLength(5);
  expect(ready.qualityValid()).toBe(true);
  expect(ready.qualityDisabled()).toBe(true);
  expect(ready.imageFormats()).toEqual([
    { value: null, label: 't:settings.imageFormat.keep' },
    { value: 'JPEG', label: 't:imageConversion.formats.JPEG' },
    { value: 'WEBP', label: 't:imageConversion.formats.WEBP' },
    { value: 'PNG', label: 't:imageConversion.formats.PNG' },
  ]);

  const section = saving();

  expect(section).toContain('[disabled]="qualityDisabled()"');
  // The filter follows the target: the shared component disables it for "Não converter".
  expect(section).toMatch(/<app-image-source-formats\s+fieldId="image-source-formats"\s+\[target\]="form\(\)\.imageFormat"/);
  expect(section).toContain('[selected]="form().sourceFormats"');
  expect(section).toContain('(selectedChange)="sourceFormats($event)"');
  expect(section).toContain('ariaDescribedBy="image-quality-help"');
  // The help sits outside any condition; the notes show the WebP notice only for WebP.
  expect(section).toContain('<app-image-encoding-notes helpId="image-quality-help" [format]="form().imageFormat" />');
  expect(section).not.toMatch(/@if \([^)]*\) \{\s*<app-image-encoding-notes/);
  expect(section.indexOf('<p-select')).toBeGreaterThan(section.indexOf("'settings.text19' | translate"));
  expect(template).toContain("{{ 'settings.text20' | translate }}");
});

it('PNG disables the quality, keeps it for the server and saves it with the filter', async () => {
  const { page, put, form } = await loaded();

  page.imageFormat('JPEG');
  expect(page.qualityDisabled()).toBe(false);
  page.imageFormat('PNG');
  expect(page.qualityDisabled()).toBe(true);
  page.sourceFormats(['JPEG', 'WEBP']);
  await form.save('downloads');

  expect(put).toHaveBeenCalledWith('api/settings/pages/downloads', {
    output: settings({ imageFormat: 'PNG', imageQuality: 100, sourceFormats: ['JPEG', 'WEBP'] }),
  });
  expect(form.outcome()?.error).toBe('');
});

it('starts an empty filter again with every format when a conversion is chosen', async () => {
  const { page } = open(settings({ sourceFormats: [] }));

  await vi.waitFor(() => expect(page.loaded()).toBe(true));
  expect(page.form().sourceFormats).toEqual([]);
  page.imageFormat('WEBP');
  expect(page.form().sourceFormats).toEqual(['JPEG', 'PNG', 'GIF', 'WEBP', 'AVIF']);

  // A chosen filter is kept when the target changes.
  page.sourceFormats(['GIF']);
  page.imageFormat('JPEG');
  expect(page.form().sourceFormats).toEqual(['GIF']);
});

it('shows the refusal of an empty filter translated and keeps the values typed', async () => {
  const { page, put, form } = await loaded();

  put.mockReturnValueOnce(throwError(() => new HttpErrorResponse({ status: 422, error: { code: 'EMPTY_IMAGE_SOURCE_FORMATS' } })));
  page.imageFormat('JPEG');
  page.sourceFormats([]);
  await form.save('downloads');

  expect(put).toHaveBeenCalledWith('api/settings/pages/downloads', { output: settings({ imageFormat: 'JPEG', sourceFormats: [] }) });
  expect(form.outcome()?.error).toBe('automationErrors.EMPTY_IMAGE_SOURCE_FORMATS');
  expect(form.outcome()?.error).toBeTruthy();
  expect(page.form()).toMatchObject({ imageFormat: 'JPEG', sourceFormats: [] });
  expect(portuguese.automationErrors.EMPTY_IMAGE_SOURCE_FORMATS).toBe('Marque ao menos um formato em "Converter só de".');
  expect(english.automationErrors.EMPTY_IMAGE_SOURCE_FORMATS).toBe('Check at least one format in "Convert only from".');
});

it('only sends the filter when the page is explicitly saved', async () => {
  const { page, put, form } = await loaded();

  page.sourceFormats(['AVIF', 'GIF', 'JPEG', 'PNG', 'WEBP']);
  expect(put).not.toHaveBeenCalled();
  await form.save('downloads');
  expect(put).toHaveBeenCalledTimes(1);
  expect(form.outcome()?.error).toBe('');
});

it('saves the chosen conversion and quality with the other download settings', async () => {
  const { page, put, form } = await loaded();

  page.imageFormat('WEBP');
  page.imageQuality(85);
  await form.save('downloads');

  expect(put).toHaveBeenCalledWith('api/settings/pages/downloads', { output: settings({ imageFormat: 'WEBP', imageQuality: 85 }) });
  expect(page.form()).toMatchObject({ imageFormat: 'WEBP', imageQuality: 85 });
  expect(form.outcome()?.error).toBe('');

  // Back to no conversion: the quality stays as typed and travels with it.
  page.imageFormat(null);
  await form.save('downloads');
  expect(put).toHaveBeenLastCalledWith('api/settings/pages/downloads', { output: settings({ imageFormat: null, imageQuality: 85 }) });
});

it('blocks saving an invalid quality with the localized message', async () => {
  const { page, put, form } = await loaded();

  page.imageFormat('JPEG');

  for (const quality of [0, 101, 50.5, null]) {
    page.imageQuality(quality);
    expect(page.qualityValid()).toBe(false);
    await form.save('downloads');
    expect(form.outcome()?.error).toBeTruthy();
  }

  expect(put).not.toHaveBeenCalled();
  expect(saving()).toMatch(
    /@if \(!qualityValid\(\)\) \{\s*<small class="field-error" role="alert"[^>]*>\s*\{\{ 'imageConversion\.qualityInvalid' \| translate: \{ min: qualityRange\.min, max: qualityRange\.max \} \}\}/,
  );
});

it('shows the server refusal of the conversion like the other errors of the form', async () => {
  const { page, put, form } = await loaded();

  put.mockReturnValueOnce(throwError(() => new HttpErrorResponse({ status: 422, error: { code: 'INVALID_IMAGE_QUALITY' } })));
  page.imageFormat('JPEG');
  page.imageQuality(90);
  await form.save('downloads');

  expect(form.outcome()?.error).toBe('automationErrors.INVALID_IMAGE_QUALITY');
  expect(form.outcome()?.error).toBeTruthy();
  expect(page.form()).toMatchObject({ imageFormat: 'JPEG', imageQuality: 90 });
});

it('has the new labels in both languages', () => {
  expect(portuguese['settings.imageFormat.label']).toBe('Converter imagens');
  expect(portuguese['settings.imageFormat.keep']).toBe('Não converter');
  expect(english['settings.imageFormat.label']).toBe('Convert images');
  expect(english['settings.imageFormat.keep']).toBe('Do not convert');
});
