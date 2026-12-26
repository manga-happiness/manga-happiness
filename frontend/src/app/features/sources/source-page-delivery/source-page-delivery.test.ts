import '@angular/compiler';
import { HttpErrorResponse } from '@angular/common/http';
import { Injector, runInInjectionContext, ɵChangeDetectionScheduler, ɵEffectScheduler } from '@angular/core';
import { SIGNAL } from '@angular/core/primitives/signals';
import { expect, it, vi } from 'vitest';
import { RuntimeApi } from '../../../core/api/runtime-api.js';
import type { Session, SourcePageDelivery as SavedPageDelivery } from '../../../core/api/runtime.models.js';
import { SourcePageDelivery } from './source-page-delivery.js';

/** The protected members the template uses, reached for the test. */
interface Component {
  saved(): SavedPageDelivery | null;
  error(): string;
  delivering(): Session['pageDelivery'];
  allow(toggle: { checked: boolean }): Promise<void>;
}

interface InputNode {
  applyValueToInputSignal(node: InputNode, value: unknown): void;
}

function setup(admin = true) {
  const api = {
    pageDelivery: vi.fn(async (): Promise<SavedPageDelivery> => ({ allowed: false, supported: true })),
    savePageDelivery: vi.fn(async (_source: string, allowed: boolean): Promise<SavedPageDelivery> => ({ allowed, supported: true })),
  };
  const injector = Injector.create({
    providers: [
      { provide: ɵChangeDetectionScheduler, useValue: { notify: () => {} } },
      { provide: ɵEffectScheduler, useFactory: () => ɵEffectScheduler.ɵprov.factory() },
      { provide: RuntimeApi, useValue: api },
    ],
  });
  const component = runInInjectionContext(injector, () => new SourcePageDelivery());
  const set = (name: 'sourceId' | 'admin' | 'session', value: unknown) => {
    const node = (component[name] as unknown as Record<symbol, InputNode>)[SIGNAL]!;

    node.applyValueToInputSignal(node, value);
  };

  set('admin', admin);
  set('sourceId', 'pt.toonlivre');
  injector.get(ɵEffectScheduler).flush();

  return { api, component: component as unknown as Component, set };
}

it('starts from the saved choice and saves the switch by itself', async () => {
  const { api, component } = setup();

  await vi.waitFor(() => expect(component.saved()).toEqual({ allowed: false, supported: true }));
  await component.allow({ checked: true });
  expect(api.savePageDelivery).toHaveBeenCalledExactlyOnceWith('pt.toonlivre', true);
  expect(component.saved()?.allowed).toBe(true);
});

it('returns the switch to the saved choice when the server refuses it', async () => {
  const { api, component } = setup();
  const toggle = { checked: true };

  await vi.waitFor(() => expect(component.saved()).not.toBeNull());
  api.savePageDelivery.mockRejectedValueOnce(new HttpErrorResponse({ status: 503, error: { code: 'RUNTIME_UNAVAILABLE' } }));
  await component.allow(toggle);
  expect(toggle.checked).toBe(false);
  expect(component.error()).not.toBe('');
});

it('never saves for a curator', async () => {
  const { api, component } = setup(false);

  await vi.waitFor(() => expect(component.saved()).not.toBeNull());
  await component.allow({ checked: true });
  expect(api.savePageDelivery).not.toHaveBeenCalled();
});

it('names the solver that delivers the pages only while it does', () => {
  const { component, set } = setup();
  const session = { id: 's', sourceId: 'pt.toonlivre', generation: 1, revision: 1 };

  set('session', { ...session, pageDelivery: { solver: 'trawl', until: Date.now() + 60_000 } });
  expect(component.delivering()?.solver).toBe('trawl');
  set('session', { ...session, pageDelivery: { solver: 'trawl', until: Date.now() - 1 } });
  expect(component.delivering()).toBeNull();
  set('session', session);
  expect(component.delivering()).toBeNull();
});
