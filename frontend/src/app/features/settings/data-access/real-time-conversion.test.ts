import '@angular/compiler';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Injector } from '@angular/core';
import { of } from 'rxjs';
import { expect, it } from 'vitest';
import { errorMessage } from '../../../core/api/api-errors.js';
import { AutomationApi } from '../../../core/api/automation-api.js';
import {
  IMAGE_CONVERSION_FORMATS,
  IMAGE_SOURCE_FORMATS,
  imageQualityValid,
  qualityApplies,
  sourceFormatsInOrder,
} from '../../../core/api/automation.models.js';
import { DownloadsApi } from '../../../core/api/downloads-api.js';
import type { DownloadSettings } from '../../../core/api/downloads.models.js';
import { RealTimeConversionApi } from '../../../core/api/real-time-conversion-api.js';
import { IMAGE_CONSUMERS, IMAGE_ORIGINS } from '../../../core/api/real-time-conversion.models.js';
import type { RealTimeConversionRule, RealTimeConversionSave } from '../../../core/api/real-time-conversion.models.js';
import { coversAllConsumers, newRuleDraft, retarget, ruleDraft, ruleEdit, sourceFormatsExcept } from './real-time-conversion.js';

const rule = (patch: Partial<RealTimeConversionRule> = {}): RealTimeConversionRule => ({
  id: 'rule-1',
  revision: '3',
  enabled: true,
  consumers: ['READING_API', 'WEB_READER'],
  origin: 'ALL',
  format: 'WEBP',
  quality: 80,
  sourceFormats: ['AVIF', 'GIF', 'JPEG', 'PNG'],
  unused: false,
  ...patch,
});

/** An HttpClient that records every call and answers [answer]. */
function http(answer: unknown = {}) {
  const calls: unknown[][] = [];
  const client = Object.fromEntries(
    ['get', 'post', 'put', 'delete'].map((method) => [
      method,
      (...args: unknown[]) => {
        calls.push([method, ...args]);

        return of(answer);
      },
    ]),
  );

  return { calls, client };
}

it('offers PNG as a target, the five filter formats and quality only for JPEG and WebP', () => {
  expect(IMAGE_CONVERSION_FORMATS).toEqual(['JPEG', 'WEBP', 'PNG']);
  expect(IMAGE_SOURCE_FORMATS).toEqual(['JPEG', 'PNG', 'GIF', 'WEBP', 'AVIF']);
  expect(IMAGE_CONSUMERS).toEqual(['WEB_READER', 'READING_API', 'OPDS']);
  expect(IMAGE_ORIGINS).toEqual(['ALL', 'DOWNLOADED_ONLY', 'ONLINE_ONLY']);
  expect([qualityApplies('JPEG'), qualityApplies('WEBP'), qualityApplies('PNG'), qualityApplies(null)]).toEqual([true, true, false, false]);
  expect([1, 100, 0, 101, 50.5, null].map(imageQualityValid)).toEqual([true, true, false, false, false, false]);
  // The server answers its canonical order; the screen lists them in its own, without repeats or unknown values.
  expect(sourceFormatsInOrder(['AVIF', 'GIF', 'JPEG', 'PNG', 'WEBP', 'PNG', 'BMP'])).toEqual(['JPEG', 'PNG', 'GIF', 'WEBP', 'AVIF']);
  expect(sourceFormatsInOrder(null)).toEqual([]);
});

it('keeps the download settings and the maintenance relative to the application, with PNG and the filter', async () => {
  const settings: DownloadSettings = {
    maxSources: 2,
    maxPages: 4,
    splitTargetHeightPx: 4096,
    saveAsCbz: true,
    splitTallImages: true,
    imageFormat: 'PNG',
    imageQuality: 85,
    sourceFormats: ['WEBP', 'AVIF'],
  };
  const { calls, client } = http(settings);
  const injector = Injector.create({ providers: [DownloadsApi, AutomationApi, { provide: HttpClient, useValue: client }] });

  try {
    expect(await injector.get(DownloadsApi).settings()).toEqual(settings);
    await injector.get(DownloadsApi).saveSettings(settings);
    await injector.get(AutomationApi).startImageFormat({ format: 'PNG', quality: null, categoryIds: [], sourceFormats: ['JPEG', 'WEBP'] });
    expect(calls).toEqual([
      ['get', 'api/settings'],
      ['put', 'api/settings', settings],
      [
        'post',
        'api/automation/chapter-maintenance/image-format',
        { format: 'PNG', quality: null, categoryIds: [], sourceFormats: ['JPEG', 'WEBP'] },
      ],
    ]);
  } finally {
    injector.destroy();
  }
});

it('reads and saves the real-time rules relative to the application, with the revision and the ordered list', async () => {
  const answer = { revision: '0', slots: 2, maxSlots: 8, rules: [], convertOpdsArchives: true };
  const { calls, client } = http(answer);
  const injector = Injector.create({ providers: [RealTimeConversionApi, { provide: HttpClient, useValue: client }] });
  const save: RealTimeConversionSave = {
    revision: '0',
    slots: 3,
    rules: [
      { id: null, enabled: true, consumers: ['READING_API'], origin: 'ALL', format: null, quality: null, sourceFormats: null },
      {
        id: 'rule-1',
        enabled: false,
        consumers: ['WEB_READER'],
        origin: 'ONLINE_ONLY',
        format: 'WEBP',
        quality: 80,
        sourceFormats: ['JPEG'],
      },
    ],
    convertOpdsArchives: false,
  };

  try {
    expect(await injector.get(RealTimeConversionApi).settings()).toEqual(answer);
    await injector.get(RealTimeConversionApi).save(save);
    expect(calls).toEqual([
      ['get', 'api/settings/real-time-conversion'],
      ['put', 'api/settings/real-time-conversion', save],
    ]);
  } finally {
    injector.destroy();
  }
});

it('maps the new refusals to translation keys', () => {
  const refusal = (status: number, code: string) => errorMessage(new HttpErrorResponse({ status, error: { code } }));

  expect(refusal(422, 'EMPTY_IMAGE_SOURCE_FORMATS')).toBe('automationErrors.EMPTY_IMAGE_SOURCE_FORMATS');
  expect(refusal(422, 'INVALID_IMAGE_SOURCE_FORMATS')).toBe('automationErrors.INVALID_IMAGE_SOURCE_FORMATS');
  expect(refusal(409, 'REAL_TIME_CONVERSION_STALE_REVISION')).toBe('realTimeConversion.errors.REAL_TIME_CONVERSION_STALE_REVISION');
  expect(refusal(422, 'REAL_TIME_CONVERSION_UNKNOWN_RULE')).toBe('realTimeConversion.errors.REAL_TIME_CONVERSION_UNKNOWN_RULE');
  expect(refusal(422, 'EMPTY_CONVERSION_CONSUMERS')).toBe('realTimeConversion.errors.EMPTY_CONVERSION_CONSUMERS');
  expect(refusal(422, 'INVALID_CONVERSION_SLOTS')).toBe('realTimeConversion.errors.INVALID_CONVERSION_SLOTS');
});

it('starts a new rule active, for every existing consumer and origin, as JPEG 100 from every other format', () => {
  const draft = newRuleDraft('new-1');

  expect(draft).toMatchObject({
    key: 'new-1',
    id: null,
    enabled: true,
    consumers: ['WEB_READER', 'READING_API', 'OPDS'],
    origin: 'ALL',
    format: 'JPEG',
    quality: 100,
    sourceFormats: ['PNG', 'GIF', 'WEBP', 'AVIF'],
    unused: false,
  });
  expect(coversAllConsumers(draft.consumers)).toBe(true);
  expect(coversAllConsumers(['WEB_READER'])).toBe(false);
  expect(sourceFormatsExcept(null)).toEqual([...IMAGE_SOURCE_FORMATS]);
});

it('follows the target with the filter of a new rule until it is edited, and remembers it afterwards', () => {
  const png = retarget(newRuleDraft('new-1'), 'PNG');

  expect(png.sourceFormats).toEqual(['JPEG', 'GIF', 'WEBP', 'AVIF']);
  expect(ruleEdit(png)).toEqual({
    id: null,
    enabled: true,
    consumers: ['WEB_READER', 'READING_API', 'OPDS'],
    origin: 'ALL',
    format: 'PNG',
    quality: null,
    sourceFormats: ['JPEG', 'GIF', 'WEBP', 'AVIF'],
  });

  // Once edited, the filter stays when the target changes.
  const edited = retarget({ ...png, sourceFormats: ['GIF'], filterFollowsTarget: false }, 'WEBP');

  expect(edited.sourceFormats).toEqual(['GIF']);
  expect(ruleEdit(edited)).toMatchObject({ format: 'WEBP', quality: 100, sourceFormats: ['GIF'] });

  // "Não converter" sends neither quality nor filter, but both come back with the target.
  const keep = retarget(edited, null);

  expect(ruleEdit(keep)).toMatchObject({ format: null, quality: null, sourceFormats: null });
  expect(ruleEdit(retarget(keep, 'JPEG'))).toMatchObject({ format: 'JPEG', quality: 100, sourceFormats: ['GIF'] });
});

it('edits the saved rules as the server answered them and sends them back unchanged', () => {
  const saved = ruleDraft(rule());

  expect(saved).toMatchObject({ key: 'rule-1', consumers: ['WEB_READER', 'READING_API'], sourceFormats: ['JPEG', 'PNG', 'GIF', 'AVIF'] });
  expect(saved.filterFollowsTarget).toBe(false);
  expect(ruleEdit(saved)).toEqual({
    id: 'rule-1',
    enabled: true,
    consumers: ['WEB_READER', 'READING_API'],
    origin: 'ALL',
    format: 'WEBP',
    quality: 80,
    sourceFormats: ['JPEG', 'PNG', 'GIF', 'AVIF'],
  });

  // A saved "Não converter" rule has neither: choosing a target starts the filter from it and quality 100.
  const keep = ruleDraft(rule({ format: null, quality: null, sourceFormats: null, unused: true }));

  expect(keep.unused).toBe(true);
  expect(ruleEdit(keep)).toMatchObject({ format: null, quality: null, sourceFormats: null });
  expect(ruleEdit(retarget(keep, 'WEBP'))).toMatchObject({ quality: 100, sourceFormats: ['JPEG', 'PNG', 'GIF', 'AVIF'] });
});
