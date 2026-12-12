import '@angular/compiler';
import { Injector, runInInjectionContext } from '@angular/core';
import { SIGNAL } from '@angular/core/primitives/signals';
import { readFileSync } from 'node:fs';
import { expect, it } from 'vitest';
import type { MaintenanceChapter, MaintenanceRun } from '../../../core/api/automation.models.js';
import { MaintenanceRunProgress } from './maintenance-run-progress.js';

const run = (patch: Partial<MaintenanceRun> = {}): MaintenanceRun => ({
  id: 'run-1',
  kind: 'CONTAINER',
  format: null,
  quality: null,
  target: 'CBZ',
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

const chapter = (patch: Partial<MaintenanceChapter> = {}): MaintenanceChapter => ({
  downloadId: 'download-190',
  workTitle: 'Solo Leveling',
  chapterTitle: 'Capítulo 190',
  filesDone: 23,
  filesTotal: 52,
  ...patch,
});

/** The protected members the template uses, reached for the test. */
interface Progress {
  active(): boolean;
  percent(): number;
  chapter(): MaintenanceChapter | null;
  chapterPercent(): number;
}

interface InputNode {
  applyValueToInputSignal(node: InputNode, value: unknown): void;
}

/** The progress of [value], as the section's template binds it. */
function progressOf(value: MaintenanceRun): Progress {
  const progress = runInInjectionContext(Injector.create({ providers: [] }), () => new MaintenanceRunProgress());
  const node = (progress.run as unknown as Record<symbol, InputNode>)[SIGNAL]!;

  node.applyValueToInputSignal(node, value);

  return progress as unknown as Progress;
}

it('shows the chapters handled and the files of the chapter in progress', () => {
  const progress = progressOf(run({ current: chapter() }));

  expect(progress.active()).toBe(true);
  expect(progress.percent()).toBe(30);
  expect(progress.chapter()).toEqual(chapter());
  expect(progress.chapterPercent()).toBe(44);
});

it('hides the files bar with no chapter in progress and once the run ends', () => {
  expect(progressOf(run()).chapter()).toBeNull();

  for (const state of ['COMPLETED', 'CANCELLED', 'FAILED'] as const) {
    const progress = progressOf(run({ state, current: chapter() }));

    expect(progress.active()).toBe(false);
    expect(progress.chapter()).toBeNull();
    expect(progress.chapterPercent()).toBe(0);
  }

  expect(progressOf(run({ state: 'CANCELLING', current: chapter() })).chapter()).not.toBeNull();
});

it('never divides by zero', () => {
  const progress = progressOf(run({ total: 0, remaining: 0, converted: 0, already: 0, current: chapter({ filesTotal: 0, filesDone: 0 }) }));

  expect(progress.percent()).toBe(0);
  expect(progress.chapterPercent()).toBe(0);
});

it('renders the titles, the counts and both bars as text with accessible names, never by colour alone', () => {
  const template = readFileSync(new URL('./maintenance-run-progress.html', import.meta.url), 'utf8');

  expect(template).toContain('<ng-content />');
  expect(template).toContain("'chapterMaintenance.currentRun' : 'chapterMaintenance.lastRun'");
  expect(template).toContain('{{ chapter.workTitle }}');
  expect(template).toContain('{{ chapter.chapterTitle }}');
  expect(template).not.toMatch(/innerHTML/i);
  expect(template).toContain(`[attr.aria-label]="'chapterMaintenance.progress' | translate"`);
  expect(template).toContain(`[attr.aria-label]="'chapterMaintenance.chapterProgress' | translate"`);
  expect(template.match(/'chapterMaintenance\.progressText'/g)).toHaveLength(1);
  expect(template.match(/'chapterMaintenance\.chapterProgressText'/g)).toHaveLength(2);
  expect(template).toContain("'chapterMaintenance.counts.already.' + run().kind | translate");

  for (const count of ['converted', 'already', 'failed', 'remaining']) {
    expect(template).toContain(`data-maintenance="${count}"`);
  }
});
