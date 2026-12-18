import '@angular/compiler';
import { readFileSync } from 'node:fs';
import { expect, it } from 'vitest';
import type { ImportBatch } from '../../../core/api/chapter-import.models.js';
import { IMPORT_TABS, outcomeCounts } from './import-list-page.js';

const read = (path: string) => readFileSync(new URL(path, import.meta.url), 'utf8');

it('lists the queue, the history and the drafts in tabs, the queue first', () => {
  const html = read('./import-list-page.html');

  expect(IMPORT_TABS).toEqual(['queue', 'history', 'drafts']);
  expect(html).toContain('<p-tabs [value]="tab()" (valueChange)="chooseTab($event)">');

  for (const panel of IMPORT_TABS) {
    expect(html).toContain(`<p-tabpanel value="${panel}">`);
  }

  // The import being applied has no handle and cannot be dragged; the others move by keyboard too.
  expect(html).toContain('[cdkDragDisabled]="batch.running || list.busy()"');
  expect(html).toContain("'imports.list.moveUp'");
  expect(html).toContain("'imports.list.moveDown'");

  for (const action of ["'imports.list.pauseAll'", "'imports.list.resumeAll'", "'imports.list.cancelAll'", "'imports.list.clearHistory'"]) {
    expect(html).toContain(action);
  }

  expect(html).toContain('routerLink="/import/chapters/new"');
  // Every tab shows how many imports it holds, and a failed import offers its retry.
  expect(html).toContain("'imports.list.tabs.' + entry | translate: { count: (tabCounts()[entry] | uiNumber) }");
  expect(html).toContain('@if (batch.retryable)');
  expect(html).toContain('(onClick)="list.retry(batch.id)"');
});

it('shows the outcomes of a finished import in a fixed order without empty ones, with why items failed', () => {
  const batch = {
    outcomes: { CANCELLED: 2, IMPORTED: 3, FAILED: 6, SKIPPED: 0 },
    reasons: { FAILED: { IMPORT_FAILED: 1, INVALID_IMAGE_BYTES: 5 }, CANCELLED: { CANCELLED: 2 }, IMPORTED: { REPLACED: 1 } },
  } as unknown as ImportBatch;

  expect(outcomeCounts(batch)).toEqual([
    { outcome: 'IMPORTED', count: 3, reasons: [] },
    {
      outcome: 'FAILED',
      count: 6,
      reasons: [
        { code: 'INVALID_IMAGE_BYTES', count: 5 },
        { code: 'IMPORT_FAILED', count: 1 },
      ],
    },
    { outcome: 'CANCELLED', count: 2, reasons: [] },
  ]);
  expect(read('./import-list-page.html')).toContain("'imports.list.reason'");
});
