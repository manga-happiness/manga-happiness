import '@angular/compiler';
import { HttpErrorResponse } from '@angular/common/http';
import { DestroyRef, Injector } from '@angular/core';
import { expect, it, vi } from 'vitest';
import { ReadingApiKeysApi } from '../../../core/api/reading-api-keys-api.js';
import { DEFAULT_OPDS_OPTIONS } from '../../../core/api/reading-api-keys.models.js';
import type { ReadingApiKey } from '../../../core/api/reading-api-keys.models.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { ReadingApiKeys } from './reading-api-keys.js';

const phone: ReadingApiKey = { id: 'k1', name: 'Phone', createdAt: 1, scopes: ['reading'], opds: DEFAULT_OPDS_OPTIONS };
const tablet: ReadingApiKey = { id: 'k2', name: 'Tablet', createdAt: 2, scopes: ['reading'], opds: DEFAULT_OPDS_OPTIONS };

function harness(api: Record<string, unknown>, accepted = true) {
  const ask = vi.fn(async () => accepted);
  const injector = Injector.create({
    providers: [
      ReadingApiKeys,
      {
        provide: ReadingApiKeysApi,
        useValue: {
          opdsChoices: vi.fn(async () => ({ automations: [] })),
          opdsStatus: vi.fn(async () => ({ opdsAllowed: true })),
          ...api,
        },
      },
      { provide: Confirmation, useValue: { ask } },
      { provide: DestroyRef, useValue: { onDestroy: () => () => undefined } },
    ],
  });

  return { keys: injector.get(ReadingApiKeys), ask, injector };
}

it('creates a key with a trimmed name, keeps the secret until dismissed and refreshes the list', async () => {
  const create = vi.fn(async (name: string) => ({ key: { ...phone, name }, secret: 'mhk_secret' }));
  const list = vi.fn().mockResolvedValueOnce([]).mockResolvedValue([phone]);
  const { keys, injector } = harness({ list, create });

  try {
    await keys.load();
    expect(keys.keys()).toEqual([]);
    expect(keys.loaded()).toBe(true);
    expect(await keys.create('   ', ['reading'])).toBe(false);
    expect(create).not.toHaveBeenCalled();
    expect(await keys.create('  Phone ', ['reading'])).toBe(true);
    expect(create).toHaveBeenCalledWith('Phone', ['reading']);
    expect(keys.created()?.secret).toBe('mhk_secret');
    expect(keys.keys()).toEqual([phone]);
    keys.dismissSecret();
    expect(keys.created()).toBeNull();
  } finally {
    injector.destroy();
  }
});

it('revokes only after the shared confirmation and reports failures with translated keys', async () => {
  const revoke = vi.fn(async () => null);
  const list = vi.fn(async () => [tablet]);
  const declined = harness({ list, revoke }, false);

  try {
    await declined.keys.revoke(phone);
    expect(declined.ask).toHaveBeenCalledWith(
      expect.objectContaining({ header: 'apiKeys.revoke.title', params: { name: 'Phone' }, destructive: true }),
      expect.anything(),
    );
    expect(revoke).not.toHaveBeenCalled();
  } finally {
    declined.injector.destroy();
  }

  const accepted = harness({ list, revoke });

  try {
    await accepted.keys.revoke(phone);
    expect(revoke).toHaveBeenCalledWith('k1');
    // The revoked key is gone from the refreshed list.
    expect(accepted.keys.keys()).toEqual([tablet]);
    expect(accepted.keys.status()).toBe('apiKeys.revoked');
  } finally {
    accepted.injector.destroy();
  }

  const failing = harness({
    list,
    create: vi.fn().mockRejectedValue(new HttpErrorResponse({ status: 400, error: { code: 'API_KEY_INVALID_NAME' } })),
  });

  try {
    expect(await failing.keys.create('x', [])).toBe(false);
    expect(failing.keys.error()).toBe('apiKeys.errors.API_KEY_INVALID_NAME');
    expect(failing.keys.created()).toBeNull();
  } finally {
    failing.injector.destroy();
  }
});

it('keeps scope and OPDS edits as a draft per key, across reloads, until the page confirms them', async () => {
  const opdsKey: ReadingApiKey = { ...phone, scopes: ['opds'] };
  let stored = [opdsKey, tablet];
  const legacy = { ...DEFAULT_OPDS_OPTIONS, cbzMediaType: 'legacy' as const };
  const { keys, injector } = harness({
    list: vi.fn(async () => stored),
    opdsChoices: vi.fn(async () => ({ automations: [{ id: 'removal', kind: 'removal' }] })),
    opdsStatus: vi.fn(async () => ({ opdsAllowed: false })),
  });

  try {
    await keys.load();
    expect(keys.choices()).toEqual([{ id: 'removal', kind: 'removal' }]);
    expect(keys.opdsAllowed()).toBe(false);
    keys.editOpds(opdsKey, legacy);
    keys.editScope(tablet, 'reading', false);
    keys.editScope(tablet, 'opds', true);
    expect(keys.keys()).toEqual([opdsKey, tablet]);
    expect(keys.shown(tablet).scopes).toEqual(['opds']);
    expect(keys.draft()).toEqual({
      keys: [
        { id: 'k1', scopes: ['opds'], opds: legacy },
        { id: 'k2', scopes: ['opds'] },
      ],
    });

    stored = [opdsKey];
    await keys.load();
    expect(keys.draft()).toEqual({ keys: [{ id: 'k1', scopes: ['opds'], opds: legacy }] });

    const saved = { ...opdsKey, opds: legacy };

    keys.applySaved([saved]);
    expect(keys.keys()).toEqual([saved]);
    expect(keys.draft()).toEqual({ keys: [{ id: 'k1', scopes: ['opds'] }] });
  } finally {
    injector.destroy();
  }
});

it('sends OPDS options only for a key that keeps the OPDS scope', async () => {
  const opdsKey: ReadingApiKey = { ...phone, scopes: ['opds', 'reading'] };
  const { keys, injector } = harness({ list: vi.fn(async () => [opdsKey]) });

  try {
    await keys.load();
    keys.editOpds(opdsKey, { ...DEFAULT_OPDS_OPTIONS, titleState: false });
    keys.editScope(opdsKey, 'opds', false);
    expect(keys.draft()).toEqual({ keys: [{ id: 'k1', scopes: ['reading'] }] });
  } finally {
    injector.destroy();
  }
});
