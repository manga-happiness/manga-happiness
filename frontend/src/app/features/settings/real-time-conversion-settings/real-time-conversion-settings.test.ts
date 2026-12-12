import '@angular/compiler';
import { HttpErrorResponse } from '@angular/common/http';
import { DestroyRef, Injector, runInInjectionContext, signal } from '@angular/core';
import { SIGNAL } from '@angular/core/primitives/signals';
import { TranslateService } from '@ngx-translate/core';
import { readFileSync } from 'node:fs';
import { expect, it, vi } from 'vitest';
import english from '../../../../i18n/en-us.json';
import portuguese from '../../../../i18n/pt-br.json';
import type { ImageConversionFormat, ImageSourceFormat } from '../../../core/api/automation.models.js';
import { RealTimeConversionApi } from '../../../core/api/real-time-conversion-api.js';
import type {
  ImageConsumer,
  RealTimeConversionRule,
  RealTimeConversionSave,
  RealTimeConversionRules as Settings,
} from '../../../core/api/real-time-conversion.models.js';
import { Language } from '../../../core/localization/language.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import type { ConfirmationRequest } from '../../../shared/ui/confirmation.js';
import type { RealTimeRuleDraft } from '../data-access/real-time-conversion.js';
import { ImageEncodingNotes } from '../image-encoding-notes/image-encoding-notes.js';
import { ImageSourceFormats } from '../image-source-formats/image-source-formats.js';
import { RealTimeConversionSettings } from './real-time-conversion-settings.js';

/** The protected members the template uses, reached for the test. */
interface Tab {
  drafts(): RealTimeRuleDraft[];
  loaded(): boolean;
  busy(): boolean;
  saved(): boolean;
  changed(): boolean;
  error(): string;
  slots(): number | null;
  maxSlots(): number;
  slotsValid(): boolean;
  targets(): { value: ImageConversionFormat | null; label: string }[];
  origins(): { value: string; label: string }[];
  add(): void;
  move(from: number, to: number): void;
  update(key: string, patch: Partial<Pick<RealTimeRuleDraft, 'enabled' | 'origin' | 'quality'>>): void;
  target(key: string, format: ImageConversionFormat | null): void;
  filter(key: string, sourceFormats: readonly ImageSourceFormat[]): void;
  allConsumers(key: string, checked: boolean): void;
  toggleConsumer(key: string, consumer: ImageConsumer, checked: boolean): void;
  coversAll(draft: RealTimeRuleDraft): boolean;
  takesQuality(draft: RealTimeRuleDraft): boolean;
  qualityValid(draft: RealTimeRuleDraft): boolean;
  slotLimit(value: number | null): void;
  convertOpdsArchives(): boolean;
  archives(checkbox: HTMLInputElement): void;
  remove(draft: RealTimeRuleDraft, index: number): Promise<void>;
  save(): Promise<void>;
}

interface InputNode {
  applyValueToInputSignal(node: InputNode, value: unknown): void;
}

const rule = (patch: Partial<RealTimeConversionRule> = {}): RealTimeConversionRule => ({
  id: 'rule-1',
  revision: '1',
  enabled: true,
  consumers: ['READING_API', 'WEB_READER'],
  origin: 'ALL',
  format: 'WEBP',
  quality: 80,
  sourceFormats: ['AVIF', 'GIF', 'JPEG', 'PNG'],
  unused: false,
  ...patch,
});

const empty: Settings = { revision: '0', slots: 2, maxSlots: 8, rules: [], convertOpdsArchives: true };

const template = readFileSync(new URL('./real-time-conversion-settings.html', import.meta.url), 'utf8');

async function open(initial: Settings = empty, accepted = true) {
  const api = {
    settings: vi.fn(async () => initial),
    save: vi.fn(async (value: RealTimeConversionSave): Promise<Settings> => ({
      revision: String(Number(value.revision) + 1),
      slots: value.slots,
      maxSlots: initial.maxSlots,
      rules: value.rules.map((edit, index) => ({ ...edit, id: edit.id ?? `saved-${index}`, revision: '1', unused: false })),
      convertOpdsArchives: value.convertOpdsArchives,
    })),
  };
  const ask = vi.fn<(request: ConfirmationRequest) => Promise<boolean>>(async () => accepted);
  const injector = Injector.create({
    providers: [
      { provide: RealTimeConversionApi, useValue: api },
      { provide: Confirmation, useValue: { ask } },
      { provide: DestroyRef, useValue: { onDestroy: () => () => {} } },
      { provide: Language, useValue: { effective: signal('en-us') } },
      { provide: TranslateService, useValue: { instant: (key: string) => `t:${key}` } },
    ],
  });
  const tab = runInInjectionContext(injector, () => new RealTimeConversionSettings()) as unknown as Tab;

  await vi.waitFor(() => expect(tab.loaded()).toBe(true));

  return { api, ask, tab, injector };
}

/** A shared child component with its inputs bound as the template binds them. */
function child<T extends object>(injector: Injector, create: () => T, inputs: Partial<Record<keyof T, unknown>>): T {
  const component = runInInjectionContext(injector, create);

  for (const [name, value] of Object.entries(inputs)) {
    const node = (component[name as keyof T] as unknown as Record<symbol, InputNode>)[SIGNAL]!;

    node.applyValueToInputSignal(node, value);
  }

  return component;
}

it('Empty list by default: no rules, two simultaneous conversions and the limit from the server', async () => {
  const { api, tab } = await open();

  expect(api.settings).toHaveBeenCalledTimes(1);
  expect(tab.drafts()).toEqual([]);
  expect(tab.slots()).toBe(2);
  expect(tab.maxSlots()).toBe(8);
  expect(tab.slotsValid()).toBe(true);
  expect(template).toMatch(
    /@if \(!drafts\(\)\.length\) \{\s*<p class="muted m-0" data-real-time="empty">\{\{ 'realTimeConversion\.empty' \| translate \}\}/,
  );
  expect(tab.targets()).toEqual([
    { value: null, label: 't:settings.imageFormat.keep' },
    { value: 'JPEG', label: 't:imageConversion.formats.JPEG' },
    { value: 'WEBP', label: 't:imageConversion.formats.WEBP' },
    { value: 'PNG', label: 't:imageConversion.formats.PNG' },
  ]);
  expect(tab.origins().map(({ value }) => value)).toEqual(['ALL', 'DOWNLOADED_ONLY', 'ONLINE_ONLY']);
});

it('checks the simultaneous conversions from 1 to the server maximum before saving', async () => {
  const { api, tab } = await open();

  for (const slots of [0, 9, 1.5, null]) {
    tab.slotLimit(slots);
    expect(tab.slotsValid()).toBe(false);
    await tab.save();
  }

  expect(api.save).not.toHaveBeenCalled();
  tab.slotLimit(8);
  await tab.save();
  expect(api.save).toHaveBeenCalledWith({ revision: '0', slots: 8, rules: [], convertOpdsArchives: true });
});

it('loads, edits and saves "Converter também as imagens dentro do CBZ"', async () => {
  const { api, tab } = await open({ ...empty, convertOpdsArchives: false });

  expect(tab.convertOpdsArchives()).toBe(false);
  tab.archives({ checked: true } as HTMLInputElement);
  expect(tab.changed()).toBe(true);
  await tab.save();
  expect(api.save).toHaveBeenCalledWith({ revision: '0', slots: 2, rules: [], convertOpdsArchives: true });
  expect(tab.convertOpdsArchives()).toBe(true);
});

it('adds a rule for every existing consumer and origin, and saves it as a new rule', async () => {
  const { api, tab } = await open();

  tab.add();
  const [draft] = tab.drafts();

  expect(draft).toMatchObject({
    id: null,
    enabled: true,
    consumers: ['WEB_READER', 'READING_API', 'OPDS'],
    origin: 'ALL',
    format: 'JPEG',
    quality: 100,
  });
  expect(tab.coversAll(draft!)).toBe(true);
  await tab.save();

  expect(api.save).toHaveBeenCalledWith({
    revision: '0',
    slots: 2,
    rules: [
      {
        id: null,
        enabled: true,
        consumers: ['WEB_READER', 'READING_API', 'OPDS'],
        origin: 'ALL',
        format: 'JPEG',
        quality: 100,
        sourceFormats: ['PNG', 'GIF', 'WEBP', 'AVIF'],
      },
    ],
    convertOpdsArchives: true,
  });
  expect(tab.saved()).toBe(true);
  expect(tab.drafts()[0]).toMatchObject({ id: 'saved-0', key: 'saved-0' });
});

it('"Todos" checks only the consumers that exist and is never saved', async () => {
  const { api, tab } = await open();

  tab.add();
  const key = tab.drafts()[0]!.key;

  tab.allConsumers(key, false);
  expect(tab.drafts()[0]!.consumers).toEqual([]);
  tab.toggleConsumer(key, 'READING_API', true);
  expect(tab.coversAll(tab.drafts()[0]!)).toBe(false);
  tab.allConsumers(key, true);
  expect(tab.drafts()[0]!.consumers).toEqual(['WEB_READER', 'READING_API', 'OPDS']);
  await tab.save();

  const [sent] = api.save.mock.calls[0]![0].rules;

  expect(sent!.consumers).toEqual(['WEB_READER', 'READING_API', 'OPDS']);
  expect(Object.keys(sent!)).not.toContain('allConsumers');
});

it('reorders with the buttons and by dragging, and saves the list in that order', async () => {
  const { api, tab } = await open({ ...empty, revision: '4', rules: [rule({ id: 'a' }), rule({ id: 'b' }), rule({ id: 'c' })] });

  tab.move(2, 1);
  expect(tab.drafts().map(({ id }) => id)).toEqual(['a', 'c', 'b']);
  // Moving past either end does nothing.
  tab.move(0, -1);
  tab.move(2, 3);
  expect(tab.drafts().map(({ id }) => id)).toEqual(['a', 'c', 'b']);
  (tab as unknown as { drop(event: { previousIndex: number; currentIndex: number }): void }).drop({ previousIndex: 0, currentIndex: 2 });
  expect(tab.drafts().map(({ id }) => id)).toEqual(['c', 'b', 'a']);
  await tab.save();

  expect(api.save.mock.calls[0]![0].revision).toBe('4');
  expect(api.save.mock.calls[0]![0].rules.map(({ id }) => id)).toEqual(['c', 'b', 'a']);
  expect(template).toContain('cdkDropList');
  expect(template).toContain('<svg lucideGripVertical');
  expect(template).toContain('(onClick)="move(index, index - 1)"');
  expect(template).toContain('(onClick)="move(index, index + 1)"');
});

it('removes a rule only after the shared confirmation', async () => {
  const declined = await open({ ...empty, rules: [rule({ id: 'a' }), rule({ id: 'b' })] }, false);

  await declined.tab.remove(declined.tab.drafts()[1]!, 1);
  expect(declined.tab.drafts()).toHaveLength(2);

  const { ask, tab } = await open({ ...empty, rules: [rule({ id: 'a' }), rule({ id: 'b' })] });

  await tab.remove(tab.drafts()[1]!, 1);
  expect(tab.drafts().map(({ id }) => id)).toEqual(['a']);
  expect(ask.mock.calls[0]![0]).toEqual({
    header: 'realTimeConversion.removeTitle',
    message: 'realTimeConversion.removeMessage',
    params: { position: 2 },
    accept: 'realTimeConversion.remove',
    reject: 'realTimeConversion.cancel',
    destructive: true,
  });
});

it('New PNG rule: the quality is disabled and the filter starts with JPEG, GIF, WebP and AVIF', async () => {
  const { api, injector, tab } = await open();

  tab.add();
  const key = tab.drafts()[0]!.key;

  tab.target(key, 'PNG');
  const draft = tab.drafts()[0]!;

  expect(tab.takesQuality(draft)).toBe(false);
  expect(draft.sourceFormats).toEqual(['JPEG', 'GIF', 'WEBP', 'AVIF']);
  expect((child(injector, () => new ImageSourceFormats(), { target: draft.format }) as unknown as { disabled(): boolean }).disabled()).toBe(
    false,
  );
  await tab.save();
  expect(api.save.mock.calls[0]![0].rules[0]).toMatchObject({
    format: 'PNG',
    quality: null,
    sourceFormats: ['JPEG', 'GIF', 'WEBP', 'AVIF'],
  });
  expect(template).toContain('[disabled]="busy() || !takesQuality(row)"');
});

it('"Não converter" disables the quality and the filter and saves neither', async () => {
  const { api, injector, tab } = await open({ ...empty, rules: [rule()] });

  tab.target('rule-1', null);
  const draft = tab.drafts()[0]!;

  expect(tab.takesQuality(draft)).toBe(false);
  expect(tab.qualityValid(draft)).toBe(true);
  expect((child(injector, () => new ImageSourceFormats(), { target: draft.format }) as unknown as { disabled(): boolean }).disabled()).toBe(
    true,
  );
  expect(template).toMatch(/<app-image-source-formats\s+\[fieldId\]="row\.key \+ '-source-formats'"\s+\[target\]="row\.format"/);
  await tab.save();
  expect(api.save.mock.calls[0]![0].rules[0]).toMatchObject({ format: null, quality: null, sourceFormats: null });
});

it('shows the notes of each rule target', async () => {
  const { injector } = await open();
  const notes = (format: ImageConversionFormat | null) =>
    child(injector, () => new ImageEncodingNotes(), { format, helpId: 'help' }) as unknown as { recommendation(): string | null };

  expect(notes('JPEG').recommendation()).toBe('imageConversion.recommendations.JPEG');
  expect(notes('PNG').recommendation()).toBe('imageConversion.recommendations.PNG');
  expect(template).toContain('<app-image-encoding-notes [helpId]="row.key + \'-quality-help\'" [format]="row.format" />');
});

it('blocks saving a JPEG or WebP rule with an invalid quality', async () => {
  const { api, tab } = await open({ ...empty, rules: [rule()] });

  tab.update('rule-1', { quality: 0 });
  expect(tab.qualityValid(tab.drafts()[0]!)).toBe(false);
  await tab.save();
  expect(api.save).not.toHaveBeenCalled();
});

it('Shadowed rule: indicates the rule the server reports as never used, until the list changes', async () => {
  const { tab } = await open({
    ...empty,
    rules: [rule({ id: 'general' }), rule({ id: 'web', consumers: ['WEB_READER'], unused: true })],
  });

  expect(tab.drafts().map(({ unused }) => unused)).toEqual([false, true]);
  expect(tab.changed()).toBe(false);
  expect(template).toMatch(
    /@if \(row\.unused && row\.enabled && !changed\(\)\) \{\s*<p class="notice warning m-0" role="note" data-real-time="unused">\{\{ 'realTimeConversion\.unused' \| translate \}\}/,
  );

  // A moved list may use it again: the indicator waits for the server's answer.
  tab.move(1, 0);
  expect(tab.changed()).toBe(true);
  await tab.save();
  expect(tab.changed()).toBe(false);
});

it('Concurrent edit: a stale revision leaves both the draft and its revision intact', async () => {
  const { api, tab } = await open({ ...empty, revision: '3', rules: [rule()] });

  tab.add();
  const drafts = tab.drafts();

  api.save.mockRejectedValueOnce(new HttpErrorResponse({ status: 409, error: { code: 'REAL_TIME_CONVERSION_STALE_REVISION' } }));
  await tab.save();

  expect(api.settings).toHaveBeenCalledTimes(1);
  expect(api.save.mock.calls.at(-1)![0].revision).toBe('3');
  expect(tab.drafts()).toEqual(drafts);
  expect(tab.error()).toBe('realTimeConversion.errors.REAL_TIME_CONVERSION_STALE_REVISION');
  expect(tab.saved()).toBe(false);
  expect(tab.busy()).toBe(false);
});

it('shows validation refusals translated, keeping the edits', async () => {
  const { api, tab } = await open();

  tab.add();
  tab.allConsumers(tab.drafts()[0]!.key, false);
  api.save.mockRejectedValueOnce(new HttpErrorResponse({ status: 422, error: { code: 'EMPTY_CONVERSION_CONSUMERS' } }));
  await tab.save();

  expect(api.settings).toHaveBeenCalledTimes(1);
  expect(tab.error()).toBe('realTimeConversion.errors.EMPTY_CONVERSION_CONSUMERS');
  expect(tab.drafts()).toHaveLength(1);
  expect(english['realTimeConversion.errors.EMPTY_CONVERSION_CONSUMERS']).toBe('Every rule needs at least one consumer.');
  expect(portuguese['realTimeConversion.errors.EMPTY_CONVERSION_CONSUMERS']).toBe('Cada regra precisa de ao menos um consumidor.');
});

it('renders every text through the translations, with complete catalogs', () => {
  expect(template).not.toMatch(/innerHTML/i);
  expect(template).toContain("{{ 'realTimeConversion.allConsumers' | translate }}");
  expect(template).toContain("{{ 'realTimeConversion.consumerNames.' + consumer | translate }}");
  expect(template).toContain('<app-save-bar');

  for (const catalog of [english, portuguese] as Record<string, unknown>[]) {
    for (const key of [
      'realTimeConversion.title',
      'realTimeConversion.consumerNames.WEB_READER',
      'realTimeConversion.consumerNames.READING_API',
      'realTimeConversion.origins.ALL',
      'realTimeConversion.origins.DOWNLOADED_ONLY',
      'realTimeConversion.origins.ONLINE_ONLY',
      'realTimeConversion.unused',
    ]) {
      expect(typeof catalog[key]).toBe('string');
    }
  }

  expect(portuguese['realTimeConversion.allConsumers']).toBe('Todos');
  expect(portuguese['realTimeConversion.origins.DOWNLOADED_ONLY']).toBe('Só baixados');
  expect(english['realTimeConversion.consumerNames.WEB_READER']).toBe('Web reader');
});
