import '@angular/compiler';
import { HttpErrorResponse } from '@angular/common/http';
import { Injector, runInInjectionContext, signal } from '@angular/core';
import { SIGNAL } from '@angular/core/primitives/signals';
import { TranslateService } from '@ngx-translate/core';
import { readFileSync } from 'node:fs';
import { expect, it, vi } from 'vitest';
import english from '../../../../i18n/en-us.json';
import portuguese from '../../../../i18n/pt-br.json';
import { AutomationApi } from '../../../core/api/automation-api.js';
import type {
  ChapterMaintenanceOverview,
  ImageConversionFormat,
  ImageFormatRequest,
  ImageSourceFormat,
  MaintenanceChapter,
  MaintenanceRun,
} from '../../../core/api/automation.models.js';
import { LibraryCategories } from '../../../core/library/library-categories.js';
import { Language } from '../../../core/localization/language.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import type { ConfirmationRequest } from '../../../shared/ui/confirmation.js';
import { ChapterMaintenanceState } from '../data-access/chapter-maintenance.js';
import { ImageEncodingNotes } from '../image-encoding-notes/image-encoding-notes.js';
import { MaintenanceRunProgress } from '../maintenance-run-progress/maintenance-run-progress.js';
import { ImageConversionSettings } from './image-conversion-settings.js';

const run = (patch: Partial<MaintenanceRun> = {}): MaintenanceRun => ({
  id: 'run-1',
  kind: 'IMAGE_FORMAT',
  format: 'JPEG',
  quality: 80,
  sourceFormats: ['AVIF', 'GIF', 'PNG', 'WEBP'],
  target: null,
  categoryIds: [],
  state: 'RUNNING',
  total: 10,
  converted: 2,
  already: 1,
  failed: 0,
  remaining: 7,
  revision: 3,
  startedAt: 100,
  finishedAt: null,
  requestedBy: 'admin-1',
  current: null,
  ...patch,
});

const containerRun = (patch: Partial<MaintenanceRun> = {}): MaintenanceRun =>
  run({ id: 'container-1', kind: 'CONTAINER', format: null, quality: null, sourceFormats: null, target: 'CBZ', ...patch });

const chapter = (patch: Partial<MaintenanceChapter> = {}): MaintenanceChapter => ({
  downloadId: 'download-190',
  workTitle: 'Solo Leveling',
  chapterTitle: 'Capítulo 190',
  filesDone: 23,
  filesTotal: 52,
  ...patch,
});

const overview = (imageFormat: MaintenanceRun | null, container: MaintenanceRun | null = null): ChapterMaintenanceOverview => ({
  imageFormat,
  container,
});

/** The protected members the template uses, reached for the test. */
interface Section {
  maintenance: ChapterMaintenanceState;
  format: { set(value: ImageConversionFormat | null): void; (): ImageConversionFormat | null };
  quality: { set(value: number | null): void; (): number | null };
  sourceFormats: { set(value: readonly ImageSourceFormat[]): void; (): readonly ImageSourceFormat[] };
  qualityDisabled(): boolean;
  runSourceFormats(): string;
  categoryIds: { set(value: readonly string[]): void; (): readonly string[] };
  formats(): { value: ImageConversionFormat; label: string }[];
  qualityValid(): boolean;
  run(): MaintenanceRun | null;
  active(): boolean;
  other(): MaintenanceRun | null;
  locked(): boolean;
  canStart(): boolean;
  error(): string;
  start(): Promise<void>;
  cancel(): Promise<void>;
}

/** The progress component's view of [value], as the template binds it. */
interface Progress {
  percent(): number;
  chapter(): MaintenanceChapter | null;
  chapterPercent(): number;
}

interface InputNode {
  applyValueToInputSignal(node: InputNode, value: unknown): void;
}

function progressOf(value: MaintenanceRun | null): Progress {
  const progress = runInInjectionContext(Injector.create({ providers: [] }), () => new MaintenanceRunProgress());
  const node = (progress.run as unknown as Record<symbol, InputNode>)[SIGNAL]!;

  node.applyValueToInputSignal(node, value);

  return progress as unknown as Progress;
}

/** Whether the shared notes, bound to [format] as the template does, show the WebP notice. */
function webpNotice(format: ImageConversionFormat | null): boolean {
  const notes = runInInjectionContext(Injector.create({ providers: [] }), () => new ImageEncodingNotes());
  const node = (notes.format as unknown as Record<symbol, InputNode>)[SIGNAL]!;

  node.applyValueToInputSignal(node, format);

  return (notes as unknown as { webp(): boolean }).webp();
}

async function open(current: MaintenanceRun | null = null, accepted = true, container: MaintenanceRun | null = null) {
  const api = {
    chapterMaintenance: vi.fn(async () => overview(current, container)),
    startImageFormat: vi.fn(async (value: ImageFormatRequest) =>
      run({
        id: 'run-2',
        format: value.format,
        quality: value.quality,
        sourceFormats: value.sourceFormats,
        categoryIds: value.categoryIds,
        startedAt: 200,
        revision: 1,
      }),
    ),
    startContainerConversion: vi.fn(),
    cancelChapterMaintenance: vi.fn(async () => overview(run({ state: 'CANCELLING', revision: 4 }), container)),
  };
  let notify = () => {};
  const stop = vi.fn();
  const ask = vi.fn<(request: ConfirmationRequest) => Promise<boolean>>(async () => accepted);
  const injector = Injector.create({
    providers: [
      ChapterMaintenanceState,
      { provide: AutomationApi, useValue: api },
      {
        provide: RuntimeStatus,
        useValue: {
          onChapterMaintenanceChange: (listener: () => void) => {
            notify = listener;

            return stop;
          },
        },
      },
      { provide: Confirmation, useValue: { ask } },
      { provide: LibraryCategories, useValue: { categories: () => [], reload: vi.fn(async () => []) } },
      { provide: Language, useValue: { effective: signal('en-us') } },
      { provide: TranslateService, useValue: { instant: (key: string) => `t:${key}` } },
    ],
  });
  const section = runInInjectionContext(injector, () => new ImageConversionSettings()) as unknown as Section;

  // The maintenance tab reads the state once for both sections.
  await section.maintenance.load();

  return {
    api,
    ask,
    stop,
    section,
    changed: () => notify(),
    destroy: () => (injector as unknown as { destroy(): void }).destroy(),
  };
}

it('Default values: no format, quality 100, every format in the filter and every category', async () => {
  const { section } = await open();

  expect(section.format()).toBeNull();
  expect(section.quality()).toBe(100);
  expect(section.sourceFormats()).toEqual(['JPEG', 'PNG', 'GIF', 'WEBP', 'AVIF']);
  expect(section.categoryIds()).toEqual([]);
  expect(section.formats()).toEqual([
    { value: 'JPEG', label: 't:imageConversion.formats.JPEG' },
    { value: 'WEBP', label: 't:imageConversion.formats.WEBP' },
    { value: 'PNG', label: 't:imageConversion.formats.PNG' },
  ]);
  expect(section.run()).toBeNull();
  expect(section.other()).toBeNull();
  expect(section.locked()).toBe(false);
  expect(section.canStart()).toBe(false);
});

it('keeps Convert disabled until a format and a quality from 1 to 100 are chosen', async () => {
  const { section } = await open();

  section.format.set('WEBP');
  expect(section.canStart()).toBe(true);

  for (const quality of [0, 101, 50.5, null]) {
    section.quality.set(quality);
    expect(section.qualityValid()).toBe(false);
    expect(section.canStart()).toBe(false);
  }

  section.quality.set(1);
  expect(section.canStart()).toBe(true);
  section.quality.set(100);
  expect(section.canStart()).toBe(true);
});

it('sends the chosen format, quality and categories and shows the new run', async () => {
  const { api, section } = await open(run({ state: 'COMPLETED', remaining: 0, converted: 9, finishedAt: 150 }));

  section.format.set('WEBP');
  section.quality.set(65);
  section.categoryIds.set(['cat-a', 'cat-b']);
  section.sourceFormats.set(['JPEG', 'PNG']);
  await section.start();

  expect(api.startImageFormat).toHaveBeenCalledWith({
    format: 'WEBP',
    quality: 65,
    categoryIds: ['cat-a', 'cat-b'],
    sourceFormats: ['JPEG', 'PNG'],
  });
  expect(section.run()).toMatchObject({ id: 'run-2', format: 'WEBP', quality: 65, sourceFormats: ['JPEG', 'PNG'], state: 'RUNNING' });
  expect(section.runSourceFormats()).toBe('t:imageConversion.formats.JPEG, t:imageConversion.formats.PNG');
  expect(section.error()).toBe('');
});

it('PNG disables the quality and starts without one, whatever was typed', async () => {
  const { api, section } = await open();

  section.format.set('JPEG');
  expect(section.qualityDisabled()).toBe(false);
  section.format.set('PNG');
  expect(section.qualityDisabled()).toBe(true);
  section.quality.set(null);
  expect(section.canStart()).toBe(true);
  await section.start();

  expect(api.startImageFormat).toHaveBeenCalledWith({
    format: 'PNG',
    quality: null,
    categoryIds: [],
    sourceFormats: ['JPEG', 'PNG', 'GIF', 'WEBP', 'AVIF'],
  });

  const template = readFileSync(new URL('./image-conversion-settings.html', import.meta.url), 'utf8');

  expect(template).toContain('[disabled]="qualityDisabled()"');
  expect(template).toContain("@if (format() !== 'PNG' && !qualityValid()) {");
});

it('shows the refusal of an empty filter translated', async () => {
  const { api, section } = await open();

  api.startImageFormat.mockRejectedValueOnce(new HttpErrorResponse({ status: 422, error: { code: 'EMPTY_IMAGE_SOURCE_FORMATS' } }));
  section.format.set('JPEG');
  section.sourceFormats.set([]);
  await section.start();

  expect(api.startImageFormat).toHaveBeenCalledWith(expect.objectContaining({ sourceFormats: [] }));
  expect(section.error()).toBe('automationErrors.EMPTY_IMAGE_SOURCE_FORMATS');
  expect(section.run()).toBeNull();
  expect(portuguese.automationErrors.EMPTY_IMAGE_SOURCE_FORMATS).toBe('Marque ao menos um formato em "Converter só de".');
  expect(english.automationErrors.EMPTY_IMAGE_SOURCE_FORMATS).toBe('Check at least one format in "Convert only from".');
});

it('PNG run: shows the format and the filter, without quality', async () => {
  const { section } = await open(run({ format: 'PNG', quality: null, sourceFormats: ['JPEG', 'WEBP'] }));

  expect(section.run()).toMatchObject({ format: 'PNG', quality: null });
  expect(section.runSourceFormats()).toBe('t:imageConversion.formats.JPEG, t:imageConversion.formats.WEBP');

  const template = readFileSync(new URL('./image-conversion-settings.html', import.meta.url), 'utf8');
  const summary = template.slice(template.indexOf('data-image-conversion="summary"'));
  const withQuality = summary.indexOf("'imageConversion.runSummary'");
  const withoutQuality = summary.indexOf("'imageConversion.runSummaryWithoutQuality'");

  expect(summary).toMatch(/^[^\n]*>\s*@if \(run\.quality !== null\) \{/);
  expect(withQuality).toBeGreaterThan(0);
  expect(withoutQuality).toBeGreaterThan(withQuality);
  expect(summary.slice(withoutQuality, summary.indexOf('</p>', withoutQuality))).not.toContain('quality');
  expect(template).toContain("{{ 'imageConversion.runSourceFormats' | translate: { formats: runSourceFormats() } }}");

  for (const catalog of [english, portuguese]) {
    expect(catalog['imageConversion.runSummaryWithoutQuality']).toBe('{{format}}: {{state}}');
  }
});

it('shows every format as the filter of a run started before it', async () => {
  const { section } = await open(run({ sourceFormats: null }));

  expect(section.runSourceFormats()).toBe(
    ['JPEG', 'PNG', 'GIF', 'WEBP', 'AVIF'].map((format) => `t:imageConversion.formats.${format}`).join(', '),
  );
});

it('shows the conflict message and the active run when another conversion holds the slot', async () => {
  const { api, section } = await open();

  api.startImageFormat.mockRejectedValueOnce(new HttpErrorResponse({ status: 409, error: { code: 'CONVERSION_ALREADY_RUNNING' } }));
  api.chapterMaintenance.mockResolvedValueOnce(overview(run({ id: 'other', startedAt: 300 })));
  section.format.set('JPEG');
  await section.start();

  expect(section.error()).toBe('automationErrors.CONVERSION_ALREADY_RUNNING');
  await vi.waitFor(() => expect(section.run()?.id).toBe('other'));
  expect(section.locked()).toBe(true);
  expect(section.canStart()).toBe(false);
});

it('locks the start controls while a run is active and shows its progress', async () => {
  const { section } = await open(run());

  section.format.set('JPEG');
  expect(section.active()).toBe(true);
  expect(section.other()).toBeNull();
  expect(section.locked()).toBe(true);
  expect(section.canStart()).toBe(false);
  expect(progressOf(section.run()).percent()).toBe(30);
});

it('cancels only after the confirmation, which uses translation keys', async () => {
  const declined = await open(run(), false);

  await declined.section.cancel();
  expect(declined.ask).toHaveBeenCalledTimes(1);
  expect(declined.api.cancelChapterMaintenance).not.toHaveBeenCalled();

  const { api, ask, section } = await open(run());

  await section.cancel();
  const [request] = ask.mock.calls[0] ?? [];

  expect(request).toEqual({
    header: 'imageConversion.cancelTitle',
    message: 'imageConversion.cancelMessage',
    accept: 'imageConversion.cancelAccept',
    reject: 'imageConversion.cancelReject',
  });
  expect(api.cancelChapterMaintenance).toHaveBeenCalledTimes(1);
  expect(section.run()?.state).toBe('CANCELLING');
  expect(section.locked()).toBe(true);
});

it('reads the run again on every chapter-maintenance notice and shows the new numbers', async () => {
  const { api, section, changed } = await open(run());

  api.chapterMaintenance.mockResolvedValueOnce(overview(run({ converted: 3, remaining: 6, revision: 4 })));
  changed();
  await vi.waitFor(() => expect(section.run()?.converted).toBe(3));
  expect(section.run()?.remaining).toBe(6);
  expect(progressOf(section.run()).percent()).toBe(40);
  expect(api.chapterMaintenance).toHaveBeenCalledTimes(2);

  // An older revision of the same run never replaces the one shown.
  api.chapterMaintenance.mockResolvedValueOnce(overview(run({ converted: 2, remaining: 7, revision: 3 })));
  await section.maintenance.load();
  expect(api.chapterMaintenance).toHaveBeenCalledTimes(3);
  expect(section.run()?.converted).toBe(3);

  api.chapterMaintenance.mockResolvedValueOnce(
    overview(run({ converted: 9, remaining: 0, state: 'COMPLETED', revision: 9, finishedAt: 500 })),
  );
  changed();
  await vi.waitFor(() => expect(section.run()?.state).toBe('COMPLETED'));
  expect(section.locked()).toBe(false);
});

it('releases the event listener with its owner', async () => {
  const { stop, destroy } = await open();

  destroy();
  expect(stop).toHaveBeenCalledTimes(1);
});

it('shows the work, the chapter and its images, advancing with every notice and restarting for the next chapter', async () => {
  const { api, section, changed } = await open(run({ current: chapter() }));

  expect(progressOf(section.run()).chapter()).toEqual(chapter());
  expect(progressOf(section.run()).chapterPercent()).toBe(44);

  api.chapterMaintenance.mockResolvedValueOnce(overview(run({ revision: 4, current: chapter({ filesDone: 24 }) })));
  changed();
  await vi.waitFor(() => expect(section.run()?.current?.filesDone).toBe(24));
  expect(progressOf(section.run()).chapterPercent()).toBe(46);
  expect(progressOf(section.run()).percent()).toBe(30);

  // Chapter 190 ends: one chapter more, and the image bar starts again with the next chapter's total.
  api.chapterMaintenance.mockResolvedValueOnce(
    overview(
      run({
        converted: 3,
        remaining: 6,
        revision: 5,
        current: chapter({ downloadId: 'download-191', chapterTitle: 'Capítulo 191', filesDone: 0, filesTotal: 30 }),
      }),
    ),
  );
  changed();
  await vi.waitFor(() => expect(section.run()?.current?.chapterTitle).toBe('Capítulo 191'));
  expect(progressOf(section.run()).chapter()).toMatchObject({ filesDone: 0, filesTotal: 30 });
  expect(progressOf(section.run()).chapterPercent()).toBe(0);
  expect(progressOf(section.run()).percent()).toBe(40);
});

it('hides the image bar once the run ends', async () => {
  const { api, section, changed } = await open(run({ current: null }));

  expect(progressOf(section.run()).chapter()).toBeNull();

  for (const [revision, state] of [
    [4, 'COMPLETED'],
    [5, 'CANCELLED'],
    [6, 'FAILED'],
  ] as const) {
    api.chapterMaintenance.mockResolvedValueOnce(overview(run({ revision, state, finishedAt: 500, current: chapter() })));
    changed();
    await vi.waitFor(() => expect(section.run()?.state).toBe(state));
    expect(progressOf(section.run()).chapter()).toBeNull();
  }
});

it('collapses the notices that arrive during a read into one more read', async () => {
  const { api, section, changed } = await open(run({ current: chapter({ filesDone: 1 }) }));
  const slow = Promise.withResolvers<ChapterMaintenanceOverview>();
  const calls = api.chapterMaintenance.mock.calls.length;

  api.chapterMaintenance
    .mockReturnValueOnce(slow.promise)
    .mockResolvedValueOnce(overview(run({ revision: 9, current: chapter({ filesDone: 9 }) })));

  for (let notice = 0; notice < 6; notice++) {
    changed();
  }

  expect(api.chapterMaintenance).toHaveBeenCalledTimes(calls + 1);
  slow.resolve(overview(run({ revision: 4, current: chapter({ filesDone: 4 }) })));
  await vi.waitFor(() => expect(section.run()?.current?.filesDone).toBe(9));
  expect(api.chapterMaintenance).toHaveBeenCalledTimes(calls + 2);
});

it('locks the controls and names the container conversion while it runs, keeping the last image run and no Cancel', async () => {
  const last = run({ state: 'COMPLETED', remaining: 0, converted: 9, finishedAt: 150 });
  const { api, section, changed } = await open(last, true, containerRun({ startedAt: 300 }));

  section.format.set('JPEG');
  expect(section.other()?.kind).toBe('CONTAINER');
  expect(section.locked()).toBe(true);
  expect(section.canStart()).toBe(false);
  expect(section.active()).toBe(false);
  expect(section.run()?.id).toBe('run-1');

  // Cancel belongs to the section of the active run.
  await section.cancel();
  expect(api.cancelChapterMaintenance).not.toHaveBeenCalled();

  // The container conversion ends: the section unlocks and the notice goes away.
  api.chapterMaintenance.mockResolvedValueOnce(
    overview(last, containerRun({ startedAt: 300, state: 'COMPLETED', revision: 9, finishedAt: 400 })),
  );
  changed();
  await vi.waitFor(() => expect(section.other()).toBeNull());
  expect(section.locked()).toBe(false);
  expect(section.canStart()).toBe(true);
});

it('renders the notice of the other maintenance as text with its name, and the shared progress with the summary', () => {
  const template = readFileSync(new URL('./image-conversion-settings.html', import.meta.url), 'utf8');

  expect(template).toMatch(/@if \(other\(\); as other\) \{\s*<p class="notice[^"]*" role="status" data-maintenance="other">/);
  expect(template).toContain(
    "'chapterMaintenance.otherRunning' | translate: { name: ('chapterMaintenance.kinds.' + other.kind | translate) }",
  );
  expect(template).toMatch(/@if \(active\(\)\) \{\s*<p-button/);
  expect(template).toContain('<app-maintenance-run-progress class="mt-6 block" [run]="run">');
  expect(template).toContain("state: ('chapterMaintenance.state.' + run.state | translate)");
  expect(template).not.toMatch(/innerHTML/i);
});

it('explains the quality and shows the WebP notice through the notes shared with the download settings', async () => {
  const { section } = await open();

  expect(webpNotice(section.format())).toBe(false);
  section.format.set('WEBP');
  expect(webpNotice(section.format())).toBe(true);
  section.format.set('JPEG');
  expect(webpNotice(section.format())).toBe(false);

  const template = readFileSync(new URL('./image-conversion-settings.html', import.meta.url), 'utf8');

  expect(template).toContain('<app-image-encoding-notes helpId="image-conversion-quality-help" [format]="format()" />');
  expect(template).toContain('ariaDescribedBy="image-conversion-quality-hint image-conversion-quality-help"');
  // The notes are outside any condition: the help is always visible, the notice follows the chosen format.
  expect(template).not.toMatch(/@if \([^)]*\) \{\s*<app-image-encoding-notes/);
  expect(template).toContain('<app-image-source-formats');
  expect(template).toContain('[target]="format()"');
  expect(template).toContain('[locked]="locked()"');
});
