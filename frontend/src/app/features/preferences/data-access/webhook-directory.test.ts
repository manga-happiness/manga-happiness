import '@angular/compiler';
import { DestroyRef, Injector } from '@angular/core';
import { expect, it, vi } from 'vitest';
import { WebhooksApi } from '../../../core/api/webhooks-api.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { WebhookDirectory } from './webhook-directory.js';

function harness(api: Record<string, unknown>) {
  const injector = Injector.create({
    providers: [
      WebhookDirectory,
      { provide: WebhooksApi, useValue: api },
      { provide: Confirmation, useValue: { ask: vi.fn(async () => true) } },
      { provide: DestroyRef, useValue: { onDestroy: () => () => undefined } },
    ],
  });

  return { directory: injector.get(WebhookDirectory), injector };
}

it('finishes loading the list when the editor resets while it loads', async () => {
  let release!: (value: unknown[]) => void;
  const list = vi.fn(() => new Promise<unknown[]>((resolve) => (release = resolve)));
  const { directory, injector } = harness({ list });

  try {
    const loading = directory.load();

    directory.startNew();
    release([]);
    await loading;
    expect(directory.loaded()).toBe(true);
    expect(directory.busy()).toBeNull();
  } finally {
    injector.destroy();
  }
});

it('drops a webhook that arrives after the editor moved to a new one', async () => {
  let release!: (value: unknown) => void;
  const get = vi.fn(() => new Promise((resolve) => (release = resolve)));
  const { directory, injector } = harness({ get, deliveries: vi.fn(async () => []) });

  try {
    const opening = directory.open('7');

    directory.startNew();
    release({ id: '7', name: 'Late' });
    await opening;
    expect(directory.editing()).toBeNull();
    expect(directory.busy()).toBeNull();
  } finally {
    injector.destroy();
  }
});
