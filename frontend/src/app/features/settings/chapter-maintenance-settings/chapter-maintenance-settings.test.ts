import '@angular/compiler';
import { Injector, runInInjectionContext } from '@angular/core';
import { readFileSync } from 'node:fs';
import { expect, it, vi } from 'vitest';
import { AutomationApi } from '../../../core/api/automation-api.js';
import { LibraryCategories } from '../../../core/library/library-categories.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { ChapterMaintenanceState } from '../data-access/chapter-maintenance.js';
import { ChapterMaintenanceSettings } from './chapter-maintenance-settings.js';

it('reads the runs once and loads the server categories for both sections', async () => {
  const chapterMaintenance = vi.fn(async () => ({ imageFormat: null, container: null }));
  const reload = vi.fn(async () => []);
  const injector = Injector.create({
    providers: [
      ChapterMaintenanceState,
      { provide: AutomationApi, useValue: { chapterMaintenance } },
      { provide: RuntimeStatus, useValue: { onChapterMaintenanceChange: () => () => {} } },
      { provide: LibraryCategories, useValue: { categories: () => [], reload } },
    ],
  });

  runInInjectionContext(injector, () => new ChapterMaintenanceSettings());
  const state = injector.get(ChapterMaintenanceState);

  await vi.waitFor(() => expect(state.loaded()).toBe(true));
  expect(chapterMaintenance).toHaveBeenCalledTimes(1);
  expect(reload).toHaveBeenCalledTimes(1);
});

it('provides one state to the image and container sections, in that order', () => {
  const component = readFileSync(new URL('./chapter-maintenance-settings.ts', import.meta.url), 'utf8');
  const template = readFileSync(new URL('./chapter-maintenance-settings.html', import.meta.url), 'utf8');

  expect(component).toContain('providers: [ChapterMaintenanceState]');
  expect(template.indexOf('<app-image-conversion-settings />')).toBeGreaterThanOrEqual(0);
  expect(template.indexOf('<app-container-conversion-settings />')).toBeGreaterThan(template.indexOf('<app-image-conversion-settings />'));
  expect(readFileSync(new URL('../image-conversion-settings/image-conversion-settings.ts', import.meta.url), 'utf8')).not.toContain(
    'providers:',
  );
  expect(readFileSync(new URL('../container-conversion-settings/container-conversion-settings.ts', import.meta.url), 'utf8')).not.toContain(
    'providers:',
  );
});
