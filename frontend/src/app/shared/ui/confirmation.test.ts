import '@angular/compiler';
import { DOCUMENT } from '@angular/common';
import { Injector } from '@angular/core';
import type { DestroyRef } from '@angular/core';
import { ConfirmationService } from '@openng/optimus-ui/api';
import type { Confirmation as OptimusConfirmation } from '@openng/optimus-ui/api';
import { describe, expect, it } from 'vitest';
import { Confirmation } from './confirmation.js';
import type { ConfirmationRequest } from './confirmation.js';

const request: ConfirmationRequest = {
  header: 'storage.covers.confirmTitle',
  message: 'storage.covers.consequence',
  accept: 'storage.covers.confirm',
  reject: 'storage.keep',
  destructive: true,
};

function setup() {
  const injector = Injector.create({
    providers: [Confirmation, ConfirmationService, { provide: DOCUMENT, useValue: { activeElement: null } }],
  });
  const service = injector.get(ConfirmationService);
  const shown: (OptimusConfirmation | null)[] = [];

  service.requireConfirmation$.subscribe((value) => shown.push(value));
  const destroyed: (() => void)[] = [];
  const owner = {
    onDestroy: (callback: () => void) => {
      destroyed.push(callback);

      return () => destroyed.splice(destroyed.indexOf(callback), 1);
    },
  } as unknown as DestroyRef;

  return {
    confirmation: injector.get(Confirmation),
    shown,
    owner,
    destroy: () => [...destroyed].forEach((callback) => callback()),
    pending: () => destroyed.length,
  };
}

describe('Confirmation', () => {
  it('opens the Optimus dialog with the request keys and resolves accept or reject', async () => {
    const { confirmation, shown, owner, pending } = setup();
    const accepted = confirmation.ask(request, owner);

    expect(confirmation.request()).toBe(request);
    expect(shown.at(-1)?.acceptButtonProps).toEqual({ severity: 'danger' });
    shown.at(-1)?.accept?.();
    await expect(accepted).resolves.toBe(true);
    expect(pending()).toBe(0);

    const rejected = confirmation.ask({ ...request, destructive: false }, owner);

    expect(shown.at(-1)?.acceptButtonProps).toEqual({});
    shown.at(-1)?.reject?.();
    await expect(rejected).resolves.toBe(false);
  });

  it('rejects the pending confirmation when another opens or the owner is destroyed', async () => {
    const { confirmation, shown, owner, destroy } = setup();
    const first = confirmation.ask(request, owner);
    const second = confirmation.ask(request, owner);

    await expect(first).resolves.toBe(false);
    destroy();
    await expect(second).resolves.toBe(false);
    expect(shown.at(-1)).toBeNull();
    // A late click on a closed confirmation changes nothing.
    shown.at(-2)?.accept?.();
    await expect(second).resolves.toBe(false);
  });
});
