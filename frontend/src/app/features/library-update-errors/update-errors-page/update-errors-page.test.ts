import '@angular/compiler';
import { Injector, runInInjectionContext, signal } from '@angular/core';
import { readFileSync } from 'node:fs';
import { expect, it, vi } from 'vitest';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { SourceAvailability } from '../../../core/source-availability/source-availability.js';
import { Confirmation, type ConfirmationRequest } from '../../../shared/ui/confirmation.js';
import { UpdateErrorsState } from '../data-access/update-errors.js';
import { UpdateErrorsPage } from './update-errors-page.js';

function page() {
  const statuses = signal<string[]>([]);
  const state = {
    statuses,
    total: signal(8),
    asOf: vi.fn(() => 700),
    refresh: vi.fn(async () => {}),
    clear: vi.fn(async () => {}),
  };
  const listeners: Record<string, () => void> = {};
  const stop = vi.fn();
  const subscribe = (name: string) => (listener: () => void) => {
    listeners[name] = listener;

    return stop;
  };
  const confirmation = { ask: vi.fn<(request: ConfirmationRequest) => Promise<boolean>>(async () => true) };
  const injector = Injector.create({
    providers: [
      { provide: UpdateErrorsState, useValue: state },
      { provide: SourceAvailability, useValue: {} },
      { provide: Confirmation, useValue: confirmation },
      {
        provide: RuntimeStatus,
        useValue: { onLibraryUpdateErrorsChange: subscribe('errors'), onChapterUpdatesChange: subscribe('chapters') },
      },
    ],
  });
  const component = runInInjectionContext(injector, () => new UpdateErrorsPage());

  return { component, state, statuses, listeners, stop, confirmation, injector };
}

it('reads the list on opening and on every notice, and stops listening when it closes', () => {
  const { state, statuses, listeners, stop, injector } = page();

  expect(state.refresh).toHaveBeenCalledTimes(1);
  listeners['errors']!();
  expect(state.refresh).toHaveBeenCalledTimes(2);
  // Reading only matters while the list is filtered by it.
  listeners['chapters']!();
  expect(state.refresh).toHaveBeenCalledTimes(2);
  statuses.set(['unread']);
  listeners['chapters']!();
  expect(state.refresh).toHaveBeenCalledTimes(3);
  injector.destroy();
  expect(stop).toHaveBeenCalledTimes(2);
});

it('asks before clearing, with the number of works, and keeps what the list knew when it asked', async () => {
  const { component, state, confirmation, injector } = page();

  confirmation.ask.mockImplementation(async () => {
    // Another work fails while the dialog is open.
    state.asOf.mockReturnValue(900);

    return true;
  });
  await component.clear();
  expect(confirmation.ask.mock.calls[0]![0]).toMatchObject({
    header: 'updateErrors.clearTitle',
    message: 'updateErrors.clearMessage',
    params: { count: 8 },
    destructive: true,
  });
  expect(state.clear).toHaveBeenCalledExactlyOnceWith(700);
  injector.destroy();
});

it('sends nothing when the cleanup is rejected', async () => {
  const { component, state, confirmation, injector } = page();

  confirmation.ask.mockResolvedValue(false);
  await component.clear();
  expect(state.clear).not.toHaveBeenCalled();
  injector.destroy();
});

it('offers the actions only with errors, blocks new attempts during a run and links to the verifications', () => {
  const html = readFileSync(new URL('./update-errors-page.html', import.meta.url), 'utf8');
  const heading = html.slice(html.indexOf('@if (errors.total()) {\n    <div'), html.indexOf('@if (errors.actionError())'));

  expect(heading).toContain('(onClick)="errors.retryAll()"');
  expect(heading).toContain('(click)="clear()"');
  expect(html.match(/errors\.retryAll\(\)|"clear\(\)"/g)).toHaveLength(2);
  expect(heading).toContain('[disabled]="errors.running() || !!errors.busy() || !errors.retryable()"');
  const row = html.slice(html.indexOf('@if (item.retryable)'), html.indexOf('</ul>'));

  expect(row).toContain('[disabled]="errors.running() || !!errors.busy()"');
  expect(row).toContain("'updateErrors.noSource' | translate");
  expect(html).toContain('@if (errors.running() && errors.total()) {\n  <p role="status" class="notice">{{ \'updateErrors.running\'');
  expect(html).toMatch(/@if \(section\.failure\.verification\) \{\s+<a [^>]*routerLink="\/interventions"/);
  expect(html).toContain('[hidden]="errors.hiddenNsfw()"');
});
