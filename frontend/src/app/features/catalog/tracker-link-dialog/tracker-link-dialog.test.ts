import '@angular/compiler';
import { Injector, runInInjectionContext, signal, ɵChangeDetectionScheduler, ɵEffectScheduler } from '@angular/core';
import { SIGNAL } from '@angular/core/primitives/signals';
import { expect, it, vi } from 'vitest';
import { TrackerLinksState } from '../data-access/tracker-links-state.js';
import { TrackerLinkDialog } from './tracker-link-dialog.js';

/** The protected members the template uses, reached for the test. */
interface Dialog {
  query(): string;
  searched(): boolean;
  select(id: string): void;
  searchTerm(term: string): void;
}

interface InputNode {
  applyValueToInputSignal(node: InputNode, value: unknown): void;
}

it('starts from the shown name without querying and searches another one only when it is chosen', () => {
  const search = vi.fn(async () => {});
  const state = {
    connections: signal([{ id: 'c1' }]),
    entries: signal(new Map()),
    ready: signal(false),
    linkOf: () => undefined,
    resetSearch: vi.fn(),
    search,
  };
  const injector = Injector.create({
    providers: [
      { provide: ɵChangeDetectionScheduler, useValue: { notify: () => {} } },
      { provide: ɵEffectScheduler, useFactory: () => ɵEffectScheduler.ɵprov.factory() },
      { provide: TrackerLinksState, useValue: state },
    ],
  });
  const component = runInInjectionContext(injector, () => new TrackerLinkDialog());
  const node = (component.workTitle as unknown as Record<symbol, InputNode>)[SIGNAL]!;
  const dialog = component as unknown as Dialog;

  node.applyValueToInputSignal(node, 'Solo Leveling');
  dialog.select('c1');
  expect(dialog.query()).toBe('Solo Leveling');
  expect(search).not.toHaveBeenCalled();
  dialog.searchTerm('Ore dake');
  expect(dialog.query()).toBe('Ore dake');
  expect(search).toHaveBeenCalledExactlyOnceWith('c1', 'Ore dake');
  injector.destroy();
});
