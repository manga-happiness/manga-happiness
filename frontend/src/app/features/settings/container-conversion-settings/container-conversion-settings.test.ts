import '@angular/compiler';
import { HttpErrorResponse } from '@angular/common/http';
import { Injector, runInInjectionContext, signal } from '@angular/core';
import { SIGNAL } from '@angular/core/primitives/signals';
import { TranslateService } from '@ngx-translate/core';
import { readFileSync } from 'node:fs';
import { expect, it, vi } from 'vitest';
import { AutomationApi } from '../../../core/api/automation-api.js';
import type {
  ChapterMaintenanceOverview,
  ContainerConversionRequest,
  ContainerTarget,
  MaintenanceChapter,
  MaintenanceRun,
} from '../../../core/api/automation.models.js';
import { LibraryCategories } from '../../../core/library/library-categories.js';
import { Language } from '../../../core/localization/language.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import type { ConfirmationRequest } from '../../../shared/ui/confirmation.js';
import { ChapterMaintenanceState } from '../data-access/chapter-maintenance.js';
import { MaintenanceRunProgress } from '../maintenance-run-progress/maintenance-run-progress.js';
import { ContainerConversionSettings } from './container-conversion-settings.js';

const run = (patch: Partial<MaintenanceRun> = {}): MaintenanceRun => ({
  id: 'container-1',
  kind: 'CONTAINER',
  format: null,
  quality: null,
  sourceFormats: null,
  target: 'CBZ',
  categoryIds: [],
  state: 'RUNNING',
  total: 100,
  converted: 40,
  already: 0,
  failed: 0,
  remaining: 60,
  revision: 3,
  startedAt: 100,
  finishedAt: null,
  requestedBy: 'admin-1',
  current: null,
  ...patch,
});

const imageRun = (patch: Partial<MaintenanceRun> = {}): MaintenanceRun =>
  run({ id: 'image-1', kind: 'IMAGE_FORMAT', format: 'WEBP', quality: 80, sourceFormats: ['JPEG', 'PNG'], target: null, ...patch });

const chapter = (patch: Partial<MaintenanceChapter> = {}): MaintenanceChapter => ({
  downloadId: 'download-190',
  workTitle: 'Solo Leveling',
  chapterTitle: 'Capítulo 190',
  filesDone: 23,
  filesTotal: 52,
  ...patch,
});

const overview = (container: MaintenanceRun | null, imageFormat: MaintenanceRun | null = null): ChapterMaintenanceOverview => ({
  imageFormat,
  container,
});

/** The protected members the template uses, reached for the test. */
interface Section {
  maintenance: ChapterMaintenanceState;
  target: { set(value: ContainerTarget | null): void; (): ContainerTarget | null };
  categoryIds: { set(value: readonly string[]): void; (): readonly string[] };
  targets(): { value: ContainerTarget; label: string }[];
  run(): MaintenanceRun | null;
  active(): boolean;
  other(): MaintenanceRun | null;
  locked(): boolean;
  canStart(): boolean;
  error(): string;
  start(): Promise<void>;
  cancel(): Promise<void>;
}

/** The progress component's view of a run, as the template binds it. */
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

async function open(current: MaintenanceRun | null = null, accepted = true, image: MaintenanceRun | null = null, read = true) {
  const api = {
    chapterMaintenance: vi.fn(async () => overview(current, image)),
    startImageFormat: vi.fn(),
    startContainerConversion: vi.fn(async (value: ContainerConversionRequest) =>
      run({
        id: 'container-2',
        target: value.target,
        categoryIds: value.categoryIds,
        converted: 0,
        remaining: 100,
        startedAt: 200,
        revision: 1,
      }),
    ),
    cancelChapterMaintenance: vi.fn(async () => overview(run({ state: 'CANCELLING', revision: 4 }), image)),
  };
  let notify = () => {};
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

            return () => {};
          },
        },
      },
      { provide: Confirmation, useValue: { ask } },
      { provide: LibraryCategories, useValue: { categories: () => [], reload: vi.fn(async () => []) } },
      { provide: Language, useValue: { effective: signal('en-us') } },
      { provide: TranslateService, useValue: { instant: (key: string) => `t:${key}` } },
    ],
  });
  const section = runInInjectionContext(injector, () => new ContainerConversionSettings()) as unknown as Section;

  // The maintenance tab reads the state once for both sections.
  if (read) {
    await section.maintenance.load();
  }

  return { api, ask, section, changed: () => notify() };
}

it('Default values: no target, every category and Convert disabled until a target is chosen', async () => {
  const { section } = await open();

  expect(section.target()).toBeNull();
  expect(section.categoryIds()).toEqual([]);
  expect(section.targets()).toEqual([
    { value: 'CBZ', label: 't:containerConversion.targets.CBZ' },
    { value: 'FOLDER', label: 't:containerConversion.targets.FOLDER' },
  ]);
  expect(section.run()).toBeNull();
  expect(section.active()).toBe(false);
  expect(section.other()).toBeNull();
  expect(section.locked()).toBe(false);
  expect(section.canStart()).toBe(false);

  section.target.set('FOLDER');
  expect(section.canStart()).toBe(true);
});

it('stays locked until the runs are read', async () => {
  const { section } = await open(null, true, null, false);

  section.target.set('CBZ');
  expect(section.maintenance.loaded()).toBe(false);
  expect(section.locked()).toBe(true);
  expect(section.canStart()).toBe(false);
});

it('sends the chosen target and categories and shows the new run', async () => {
  const { api, section } = await open(run({ state: 'COMPLETED', remaining: 0, converted: 100, finishedAt: 150 }));

  section.target.set('FOLDER');
  section.categoryIds.set(['cat-a', 'cat-b']);
  await section.start();

  expect(api.startContainerConversion).toHaveBeenCalledWith({ target: 'FOLDER', categoryIds: ['cat-a', 'cat-b'] });
  expect(section.run()).toMatchObject({ id: 'container-2', target: 'FOLDER', state: 'RUNNING' });
  expect(section.active()).toBe(true);
  expect(section.error()).toBe('');
});

it('shows the conflict message and the maintenance holding the slot', async () => {
  const { api, section } = await open();

  api.startContainerConversion.mockRejectedValueOnce(new HttpErrorResponse({ status: 409, error: { code: 'CONVERSION_ALREADY_RUNNING' } }));
  api.chapterMaintenance.mockResolvedValueOnce(overview(null, imageRun({ startedAt: 300 })));
  section.target.set('CBZ');
  await section.start();

  expect(section.error()).toBe('automationErrors.CONVERSION_ALREADY_RUNNING');
  await vi.waitFor(() => expect(section.other()?.kind).toBe('IMAGE_FORMAT'));
  expect(section.locked()).toBe(true);
  expect(section.canStart()).toBe(false);
});

it('shows an invalid target as a translated validation message', async () => {
  const { api, section } = await open();

  api.startContainerConversion.mockRejectedValueOnce(new HttpErrorResponse({ status: 422, error: { code: 'INVALID_CONTAINER_TARGET' } }));
  section.target.set('CBZ');
  await section.start();

  expect(section.error()).toBe('automationErrors.INVALID_CONTAINER_TARGET');
  expect(section.locked()).toBe(false);
});

it('cancels only after a destructive confirmation with translation keys', async () => {
  const declined = await open(run(), false);

  await declined.section.cancel();
  expect(declined.ask).toHaveBeenCalledTimes(1);
  expect(declined.api.cancelChapterMaintenance).not.toHaveBeenCalled();

  const { api, ask, section } = await open(run());

  await section.cancel();
  const [request] = ask.mock.calls[0] ?? [];

  expect(request).toEqual({
    header: 'containerConversion.cancelTitle',
    message: 'containerConversion.cancelMessage',
    accept: 'containerConversion.cancelAccept',
    reject: 'containerConversion.cancelReject',
    destructive: true,
  });
  expect(api.cancelChapterMaintenance).toHaveBeenCalledTimes(1);
  expect(section.run()?.state).toBe('CANCELLING');
  expect(section.locked()).toBe(true);
});

it('advances both bars on every chapter-maintenance notice and restarts the files bar for the next chapter', async () => {
  const { api, section, changed } = await open(run({ current: chapter() }));

  expect(progressOf(section.run()).percent()).toBe(40);
  expect(progressOf(section.run()).chapter()).toEqual(chapter());
  expect(progressOf(section.run()).chapterPercent()).toBe(44);

  api.chapterMaintenance.mockResolvedValueOnce(overview(run({ revision: 4, current: chapter({ filesDone: 52 }) })));
  changed();
  await vi.waitFor(() => expect(section.run()?.current?.filesDone).toBe(52));
  expect(progressOf(section.run()).chapterPercent()).toBe(100);

  api.chapterMaintenance.mockResolvedValueOnce(
    overview(
      run({
        converted: 41,
        remaining: 59,
        revision: 5,
        current: chapter({ downloadId: 'download-191', chapterTitle: 'Capítulo 191', filesDone: 0, filesTotal: 30 }),
      }),
    ),
  );
  changed();
  await vi.waitFor(() => expect(section.run()?.converted).toBe(41));
  expect(progressOf(section.run()).percent()).toBe(41);
  expect(progressOf(section.run()).chapter()).toMatchObject({ chapterTitle: 'Capítulo 191', filesDone: 0, filesTotal: 30 });
  expect(progressOf(section.run()).chapterPercent()).toBe(0);

  api.chapterMaintenance.mockResolvedValueOnce(
    overview(run({ converted: 100, remaining: 0, state: 'COMPLETED', revision: 9, finishedAt: 500 })),
  );
  changed();
  await vi.waitFor(() => expect(section.run()?.state).toBe('COMPLETED'));
  expect(progressOf(section.run()).chapter()).toBeNull();
  expect(section.active()).toBe(false);
  expect(section.locked()).toBe(false);
});

it('locks the controls and names the image conversion while it runs, without Cancel here', async () => {
  const last = run({ state: 'COMPLETED', remaining: 0, converted: 100, finishedAt: 150 });
  const { api, section, changed } = await open(last, true, imageRun({ startedAt: 300 }));

  section.target.set('CBZ');
  expect(section.other()?.kind).toBe('IMAGE_FORMAT');
  expect(section.locked()).toBe(true);
  expect(section.canStart()).toBe(false);
  expect(section.active()).toBe(false);
  expect(section.run()?.id).toBe('container-1');

  await section.cancel();
  expect(api.cancelChapterMaintenance).not.toHaveBeenCalled();

  api.chapterMaintenance.mockResolvedValueOnce(
    overview(last, imageRun({ startedAt: 300, state: 'CANCELLED', revision: 9, finishedAt: 400 })),
  );
  changed();
  await vi.waitFor(() => expect(section.other()).toBeNull());
  expect(section.canStart()).toBe(true);
});

it('renders the state, the notice and the CBZ setting note as text, never by colour alone', () => {
  const template = readFileSync(new URL('./container-conversion-settings.html', import.meta.url), 'utf8');

  expect(template).toContain("{{ 'containerConversion.settingUnchanged' | translate }}");
  expect(template).toMatch(/@if \(other\(\); as other\) \{\s*<p class="notice[^"]*" role="status" data-maintenance="other">/);
  expect(template).toContain(
    "'chapterMaintenance.otherRunning' | translate: { name: ('chapterMaintenance.kinds.' + other.kind | translate) }",
  );
  expect(template).toContain("target: ('containerConversion.targets.' + run.target | translate)");
  expect(template).toContain("state: ('chapterMaintenance.state.' + run.state | translate)");
  expect(template).toMatch(/@if \(active\(\)\) \{\s*<p-button/);
  expect(template).toContain('<app-maintenance-run-progress class="mt-6 block" [run]="run">');
  expect(template).toContain('<app-category-multi-select');
  expect(template).toMatch(
    /<ng-template #loadingicon><svg lucideLoaderCircle class="size-4 motion-safe:animate-spin"><\/svg><\/ng-template>/,
  );
  expect(template).not.toMatch(/innerHTML/i);
});
