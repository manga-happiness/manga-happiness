import '@angular/compiler';
import { DestroyRef, Injector, runInInjectionContext, type WritableSignal } from '@angular/core';
import { readFileSync } from 'node:fs';
import { expect, it, vi } from 'vitest';
import { ProxiesApi } from '../../../core/api/proxies-api.js';
import type { ProxyEndpointDraft, ProxyEntryEdit, ProxyList } from '../../../core/api/proxy.models.js';
import { emptyProxyCredential, proxyCategories } from '../../../core/api/proxy.models.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { ProxyFields } from '../proxy-fields/proxy-fields.js';
import { ProxySettings } from './proxy-settings.js';

interface Tab {
  drafts(): { edit: ProxyEntryEdit }[];
  move(from: number, to: number): void;
  save(): Promise<void>;
}

const listed: ProxyList = {
  listRevision: '0',
  proxies: ['first', 'second'].map((id) => ({
    id,
    name: id,
    address: 'http://proxy.example:3128',
    enabled: true,
    categories: [],
    allCategories: true,
    hasCredential: false,
    credentialMissing: false,
    unused: id === 'second',
  })),
  effective: Object.fromEntries(proxyCategories.map((category) => [category, 'first'])) as ProxyList['effective'],
};

function fixture() {
  const api = {
    list: vi.fn(async () => listed),
    save: vi.fn(async () => listed),
    test: vi.fn(async () => ({ status: 'OK', latencyMs: 3 })),
  };
  const injector = Injector.create({
    providers: [
      { provide: ProxiesApi, useValue: api },
      { provide: Confirmation, useValue: { ask: vi.fn(async () => true) } },
      { provide: DestroyRef, useValue: { onDestroy: () => () => {} } },
    ],
  });

  return { api, injector };
}

it('reorders the server list and saves without requiring a test', async () => {
  const { api, injector } = fixture();
  const tab = runInInjectionContext(injector, () => new ProxySettings()) as unknown as Tab;

  await vi.waitFor(() => expect(tab.drafts()).toHaveLength(2));
  tab.move(1, 0);
  expect(tab.drafts().map(({ edit }) => edit.id)).toEqual(['second', 'first']);
  await tab.save();
  expect(api.save).toHaveBeenCalledWith('0', [expect.objectContaining({ id: 'second' }), expect.objectContaining({ id: 'first' })]);
  expect(api.test).not.toHaveBeenCalled();
});

it('tests the draft without saving it', async () => {
  const { api, injector } = fixture();
  const fields = runInInjectionContext(injector, () => new ProxyFields()) as unknown as {
    draft: WritableSignal<ProxyEndpointDraft>;
    test(): Promise<void>;
  };
  const draft = { address: 'http://127.0.0.1:8090', credential: emptyProxyCredential() };

  fields.draft.set(draft);
  await fields.test();
  expect(api.test).toHaveBeenCalledWith(draft, undefined, undefined);
  expect(api.save).not.toHaveBeenCalled();
});

it('binds the source proxy to its own panel and hides editing controls from curators', () => {
  const source = readFileSync(new URL('../../sources/source-settings/source-settings.html', import.meta.url), 'utf8');
  const proxy = readFileSync(new URL('../../sources/source-proxy-settings/source-proxy-settings.html', import.meta.url), 'utf8');

  expect(source).toContain('<app-source-proxy-settings [sourceId]="source().id" [admin]="admin()"');
  expect(source).not.toContain('name="proxy"');
  expect(proxy).toMatch(/@if \(admin\(\)\)\s*\{\s*<div class="field">/);
  expect(proxy).toContain('config.inheritedProxyName');
  expect(proxy).toContain('proxies.solverWarning');
});
