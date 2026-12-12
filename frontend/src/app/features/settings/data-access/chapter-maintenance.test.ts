import '@angular/compiler';
import { HttpErrorResponse } from '@angular/common/http';
import { Injector, runInInjectionContext } from '@angular/core';
import { expect, it, vi } from 'vitest';
import { AutomationApi } from '../../../core/api/automation-api.js';
import type {
  ChapterMaintenanceOverview,
  ContainerConversionRequest,
  ImageFormatRequest,
  MaintenanceRun,
} from '../../../core/api/automation.models.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { ChapterMaintenanceState } from './chapter-maintenance.js';

const image = (patch: Partial<MaintenanceRun> = {}): MaintenanceRun => ({
  id: 'image-1',
  kind: 'IMAGE_FORMAT',
  format: 'JPEG',
  quality: 80,
  sourceFormats: ['AVIF', 'GIF', 'PNG', 'WEBP'],
  target: null,
  categoryIds: [],
  state: 'COMPLETED',
  total: 10,
  converted: 9,
  already: 1,
  failed: 0,
  remaining: 0,
  revision: 3,
  startedAt: 100,
  finishedAt: 150,
  requestedBy: 'admin-1',
  current: null,
  ...patch,
});

const container = (patch: Partial<MaintenanceRun> = {}): MaintenanceRun =>
  image({ id: 'container-1', kind: 'CONTAINER', format: null, quality: null, sourceFormats: null, target: 'CBZ', ...patch });

const overview = (imageFormat: MaintenanceRun | null = null, containerRun: MaintenanceRun | null = null): ChapterMaintenanceOverview => ({
  imageFormat,
  container: containerRun,
});

function open(initial: ChapterMaintenanceOverview = overview()) {
  const api = {
    chapterMaintenance: vi.fn(async () => initial),
    startImageFormat: vi.fn(async (value: ImageFormatRequest) =>
      image({
        id: 'image-2',
        ...value,
        state: 'RUNNING',
        remaining: 10,
        converted: 0,
        already: 0,
        startedAt: 300,
        revision: 1,
        finishedAt: null,
      }),
    ),
    startContainerConversion: vi.fn(async (value: ContainerConversionRequest) =>
      container({
        id: 'container-2',
        ...value,
        state: 'RUNNING',
        remaining: 10,
        converted: 0,
        startedAt: 300,
        revision: 1,
        finishedAt: null,
      }),
    ),
    cancelChapterMaintenance: vi.fn(async () => overview()),
  };
  let notify = () => {};
  const stop = vi.fn();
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
    ],
  });
  const state = runInInjectionContext(injector, () => injector.get(ChapterMaintenanceState));

  return {
    api,
    state,
    stop,
    changed: () => notify(),
    destroy: () => (injector as unknown as { destroy(): void }).destroy(),
  };
}

it('reads the last run of each maintenance, with none active', async () => {
  const { state } = open(overview(image(), container({ startedAt: 200 })));

  expect(state.loaded()).toBe(false);
  await state.load();

  expect(state.loaded()).toBe(true);
  expect(state.imageFormat()?.id).toBe('image-1');
  expect(state.container()?.id).toBe('container-1');
  expect(state.active()).toBeNull();
  expect(state.loadError()).toBe('');
});

it('exposes the active run of any kind', async () => {
  const running = container({ state: 'RUNNING', remaining: 4, startedAt: 200 });
  const { state, api } = open(overview(image(), running));

  await state.load();
  expect(state.active()).toBe(running);

  api.chapterMaintenance.mockResolvedValueOnce(
    overview(image({ id: 'image-3', state: 'CANCELLING', startedAt: 400, revision: 1 }), container()),
  );
  await state.load();
  expect(state.active()?.kind).toBe('IMAGE_FORMAT');
});

it('sends one read at a time and collapses the notices that arrive during a read into one more read', async () => {
  const { api, state, changed } = open();
  const slow = Promise.withResolvers<ChapterMaintenanceOverview>();

  api.chapterMaintenance
    .mockReturnValueOnce(slow.promise)
    .mockResolvedValueOnce(overview(null, container({ state: 'RUNNING', revision: 9, converted: 5, remaining: 5 })));

  for (let notice = 0; notice < 6; notice++) {
    changed();
  }

  expect(api.chapterMaintenance).toHaveBeenCalledTimes(1);
  slow.resolve(overview(null, container({ state: 'RUNNING', revision: 4, converted: 1, remaining: 9 })));
  await vi.waitFor(() => expect(state.container()?.revision).toBe(9));
  expect(api.chapterMaintenance).toHaveBeenCalledTimes(2);
});

it('never replaces the run shown for a kind with an older one', async () => {
  const { api, state } = open(overview(image({ revision: 5, converted: 9 }), container({ revision: 5, startedAt: 200 })));

  await state.load();

  // An earlier revision of the same run, and a run started before the one shown.
  api.chapterMaintenance.mockResolvedValueOnce(
    overview(image({ revision: 4, converted: 3 }), container({ id: 'container-0', startedAt: 50, revision: 9 })),
  );
  await state.load();
  expect(state.imageFormat()).toMatchObject({ id: 'image-1', converted: 9 });
  expect(state.container()).toMatchObject({ id: 'container-1', revision: 5 });

  // A newer run of one kind never touches the other kind.
  api.chapterMaintenance.mockResolvedValueOnce(
    overview(image({ revision: 5, converted: 9 }), container({ id: 'container-2', startedAt: 300, revision: 1 })),
  );
  await state.load();
  expect(state.imageFormat()?.id).toBe('image-1');
  expect(state.container()?.id).toBe('container-2');
});

it('starts an image format conversion with a copy of the categories and shows it', async () => {
  const { api, state } = open(overview(image()));

  await state.load();
  const categoryIds = ['cat-a'];
  const accepted = await state.startImageFormat({ format: 'WEBP', quality: 65, categoryIds, sourceFormats: ['JPEG', 'PNG'] });

  expect(accepted).toBe(true);
  expect(api.startImageFormat).toHaveBeenCalledWith({
    format: 'WEBP',
    quality: 65,
    categoryIds: ['cat-a'],
    sourceFormats: ['JPEG', 'PNG'],
  });
  expect(api.startImageFormat.mock.calls[0]?.[0].categoryIds).not.toBe(categoryIds);
  expect(state.imageFormat()).toMatchObject({ id: 'image-2', format: 'WEBP', state: 'RUNNING' });
  expect(state.active()?.id).toBe('image-2');
  expect(state.busy()).toBeNull();
  expect(state.error()).toBeNull();
});

it('starts a container conversion and keeps the image run shown', async () => {
  const { api, state } = open(overview(image()));

  await state.load();
  expect(await state.startContainer({ target: 'FOLDER', categoryIds: [] })).toBe(true);

  expect(api.startContainerConversion).toHaveBeenCalledWith({ target: 'FOLDER', categoryIds: [] });
  expect(state.container()).toMatchObject({ id: 'container-2', target: 'FOLDER', state: 'RUNNING' });
  expect(state.imageFormat()?.id).toBe('image-1');
  expect(state.active()?.kind).toBe('CONTAINER');
});

it('shows the busy action while it is sent and refuses a second one', async () => {
  const { api, state } = open();
  const slow = Promise.withResolvers<MaintenanceRun>();

  await state.load();
  api.startContainerConversion.mockReturnValueOnce(slow.promise);
  const first = state.startContainer({ target: 'CBZ', categoryIds: [] });

  expect(state.busy()).toBe('start-container');
  expect(await state.startImageFormat({ format: 'JPEG', quality: 80, categoryIds: [], sourceFormats: ['PNG'] })).toBe(false);
  expect(api.startImageFormat).not.toHaveBeenCalled();
  slow.resolve(container({ state: 'RUNNING', startedAt: 300 }));
  expect(await first).toBe(true);
  expect(state.busy()).toBeNull();

  // The active run of the other kind keeps the slot.
  expect(await state.startImageFormat({ format: 'JPEG', quality: 80, categoryIds: [], sourceFormats: ['PNG'] })).toBe(false);
  expect(api.startImageFormat).not.toHaveBeenCalled();
});

it('keeps an error with the maintenance that failed and shows the run holding the slot after a conflict', async () => {
  const { api, state } = open();

  await state.load();
  api.startContainerConversion.mockRejectedValueOnce(new HttpErrorResponse({ status: 409, error: { code: 'CONVERSION_ALREADY_RUNNING' } }));
  api.chapterMaintenance.mockResolvedValueOnce(overview(image({ id: 'other', state: 'RUNNING', startedAt: 400, revision: 1 })));

  expect(await state.startContainer({ target: 'CBZ', categoryIds: [] })).toBe(false);
  expect(state.error()).toEqual({ kind: 'CONTAINER', message: 'automationErrors.CONVERSION_ALREADY_RUNNING' });
  await vi.waitFor(() => expect(state.active()?.id).toBe('other'));

  api.startImageFormat.mockRejectedValueOnce(new HttpErrorResponse({ status: 422, error: { code: 'INVALID_IMAGE_QUALITY' } }));
  api.chapterMaintenance.mockResolvedValueOnce(overview());
  await state.load();
  expect(state.imageFormat()).toBeNull();
  expect(await state.startImageFormat({ format: 'JPEG', quality: 80, categoryIds: [], sourceFormats: ['PNG'] })).toBe(false);
  expect(state.error()).toEqual({ kind: 'IMAGE_FORMAT', message: 'automationErrors.INVALID_IMAGE_QUALITY' });
});

it('cancels the active run of any kind and shows what the server answered', async () => {
  const running = container({ state: 'RUNNING', remaining: 6, startedAt: 200, revision: 2 });
  const { api, state } = open(overview(image(), running));

  await state.load();
  api.cancelChapterMaintenance.mockResolvedValueOnce(overview(image(), { ...running, state: 'CANCELLING', revision: 3 }));
  await state.cancel();

  expect(api.cancelChapterMaintenance).toHaveBeenCalledTimes(1);
  expect(state.container()?.state).toBe('CANCELLING');
  expect(state.active()?.id).toBe('container-1');

  api.cancelChapterMaintenance.mockRejectedValueOnce(new HttpErrorResponse({ status: 503, error: { code: 'RUNTIME_UNAVAILABLE' } }));
  await state.cancel();
  expect(state.error()?.kind).toBe('CONTAINER');
});

it('does not send a cancellation without an active run', async () => {
  const { api, state } = open(overview(image()));

  await state.load();
  await state.cancel();
  expect(api.cancelChapterMaintenance).not.toHaveBeenCalled();
});

it('keeps a run an action returned when a read sent before it answers without one', async () => {
  const { api, state } = open();
  const slow = Promise.withResolvers<ChapterMaintenanceOverview>();

  await state.load();
  api.chapterMaintenance.mockReturnValueOnce(slow.promise);
  const read = state.load();

  await state.startContainer({ target: 'CBZ', categoryIds: [] });
  slow.resolve(overview());
  await read;
  expect(state.container()?.id).toBe('container-2');
});

it('keeps the runs shown when a read fails, and releases the event listener with its owner', async () => {
  const { api, state, stop, destroy } = open(overview(image()));

  await state.load();
  api.chapterMaintenance.mockRejectedValueOnce(new HttpErrorResponse({ status: 503, error: { code: 'RUNTIME_UNAVAILABLE' } }));
  await state.load();
  expect(state.loadError()).not.toBe('');
  expect(state.imageFormat()?.id).toBe('image-1');

  destroy();
  expect(stop).toHaveBeenCalledTimes(1);
});
