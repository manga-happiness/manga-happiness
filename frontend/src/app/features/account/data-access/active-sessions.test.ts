import '@angular/compiler';
import { HttpErrorResponse } from '@angular/common/http';
import { DestroyRef, Injector } from '@angular/core';
import { readFileSync } from 'node:fs';
import { expect, it, vi } from 'vitest';
import { AccountSecurityApi } from '../../../core/api/account-security-api.js';
import type { ActiveSession } from '../../../core/api/account-security.models.js';
import { AuthSession } from '../../../core/auth/auth-session.js';
import { fakeAuthSession } from '../../../core/auth/auth-session.fake.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { ActiveSessions } from './active-sessions.js';
import { deviceSummary } from './device-summary.js';

const laptop: ActiveSession = {
  id: 's-laptop',
  createdAt: 1,
  lastUsedAt: 5,
  userAgent: 'Mozilla/5.0 (X11; Linux x86_64; rv:140.0) Gecko/20100101 Firefox/140.0',
  clientAddress: '192.168.0.10',
  current: false,
};
const phone: ActiveSession = {
  id: 's-phone',
  createdAt: 2,
  lastUsedAt: 3,
  userAgent: null,
  clientAddress: null,
  current: false,
};
const here: ActiveSession = {
  id: 's-here',
  createdAt: 3,
  lastUsedAt: 4,
  userAgent: 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36',
  clientAddress: '127.0.0.1',
  current: true,
};

function setup(api: Partial<Record<keyof AccountSecurityApi, unknown>>, accept = true) {
  const auth = fakeAuthSession('reader');
  const signedOut = vi.spyOn(auth, 'signedOut');
  const confirmation = { ask: vi.fn(async () => accept) };
  const injector = Injector.create({
    providers: [
      ActiveSessions,
      { provide: AccountSecurityApi, useValue: { sessions: vi.fn(async () => [phone, laptop, here]), ...api } },
      { provide: AuthSession, useValue: auth },
      { provide: Confirmation, useValue: confirmation },
      { provide: DestroyRef, useValue: { onDestroy: () => () => {} } },
    ],
  });

  return { sessions: injector.get(ActiveSessions), confirmation, signedOut };
}

it('lists the current session first, then by last use', async () => {
  const f = setup({});

  await f.sessions.load();
  expect(f.sessions.sessions().map((s) => s.id)).toEqual(['s-here', 's-laptop', 's-phone']);
  expect(f.sessions.others()).toBe(2);
  expect(f.sessions.loaded()).toBe(true);
});

it('ends another session after a danger confirmation and does nothing when declined', async () => {
  const endSession = vi.fn(async () => null);
  const declined = setup({ endSession }, false);

  await declined.sessions.load();
  expect(await declined.sessions.end(laptop)).toBe(false);
  expect(declined.confirmation.ask).toHaveBeenCalledWith(
    expect.objectContaining({ header: 'account.sessions.endConfirm.header', destructive: true }),
    expect.anything(),
  );
  expect(endSession).not.toHaveBeenCalled();

  const f = setup({ endSession });

  await f.sessions.load();
  expect(await f.sessions.end(laptop)).toBe(true);
  expect(endSession).toHaveBeenCalledExactlyOnceWith('s-laptop');
  expect(f.sessions.sessions().map((s) => s.id)).toEqual(['s-here', 's-phone']);
  expect(f.sessions.status()).toBe('account.sessions.ended');
  expect(f.signedOut).not.toHaveBeenCalled();
});

it('ending the current session returns to the login like logging out', async () => {
  const endSession = vi.fn(async () => null);
  const f = setup({ endSession });

  await f.sessions.load();
  expect(await f.sessions.end(here)).toBe(true);
  expect(f.confirmation.ask).toHaveBeenCalledWith(
    expect.objectContaining({ header: 'account.sessions.endCurrentConfirm.header', destructive: true }),
    expect.anything(),
  );
  expect(endSession).toHaveBeenCalledExactlyOnceWith('s-here');
  expect(f.signedOut).toHaveBeenCalledOnce();
});

it('ends every other session after confirmation and keeps the current one', async () => {
  const endOtherSessions = vi.fn(async () => null);
  const f = setup({ endOtherSessions });

  await f.sessions.load();
  expect(await f.sessions.endOthers()).toBe(true);
  expect(f.confirmation.ask).toHaveBeenCalledWith(
    expect.objectContaining({ header: 'account.sessions.endOthersConfirm.header', destructive: true }),
    expect.anything(),
  );
  expect(endOtherSessions).toHaveBeenCalledOnce();
  expect(f.sessions.sessions().map((s) => s.id)).toEqual(['s-here']);
  expect(f.sessions.status()).toBe('account.sessions.othersEnded');
  // Nothing else to end.
  expect(await f.sessions.endOthers()).toBe(false);
  expect(f.confirmation.ask).toHaveBeenCalledOnce();
});

it('reads the list again when a session had already ended', async () => {
  const sessions = vi.fn(async () => [phone, laptop, here]);
  const f = setup({
    sessions,
    endSession: async () => Promise.reject(new HttpErrorResponse({ status: 404, error: { code: 'SESSION_NOT_FOUND' } })),
  });

  await f.sessions.load();
  sessions.mockResolvedValueOnce([here]);
  expect(await f.sessions.end(laptop)).toBe(false);
  expect(f.sessions.error()).toBe('accountErrors.SESSION_NOT_FOUND');
  await vi.waitFor(() => expect(f.sessions.sessions().map((s) => s.id)).toEqual(['s-here']));
});

it('summarizes the device from the User-Agent by a simple match', () => {
  expect(deviceSummary(here.userAgent)).toEqual({ browser: 'Chrome', system: 'Windows' });
  expect(deviceSummary(laptop.userAgent)).toEqual({ browser: 'Firefox', system: 'Linux' });
  expect(
    deviceSummary(
      'Mozilla/5.0 (iPhone; CPU iPhone OS 18_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.5 Mobile/15E148 Safari/604.1',
    ),
  ).toEqual({ browser: 'Safari', system: 'iOS' });
  expect(
    deviceSummary(
      'Mozilla/5.0 (Linux; Android 15; SM-S921B) AppleWebKit/537.36 (KHTML, like Gecko) SamsungBrowser/28.0 Chrome/130.0.0.0 Mobile Safari/537.36',
    ),
  ).toEqual({ browser: 'Samsung Internet', system: 'Android' });
  expect(
    deviceSummary(
      'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36 Edg/143.0.0.0',
    ),
  ).toEqual({ browser: 'Edge', system: 'macOS' });
  expect(deviceSummary('curl/8.11.1')).toEqual({ browser: null, system: null });
  expect(deviceSummary(null)).toEqual({ browser: null, system: null });
});

it('shows each session with its facts, this session marked, and buttons reachable by keyboard', () => {
  const template = readFileSync(new URL('../active-sessions-section/active-sessions-section.html', import.meta.url), 'utf8');

  expect(template).toContain("'account.sessions.current'");
  expect(template).toContain("session.createdAt | uiDate: 'dateTime'");
  expect(template).toContain("session.lastUsedAt | uiDate: 'dateTime'");
  expect(template).toContain('{{ session.userAgent }}');
  expect(template).toMatch(/<button\s+type="button"\s+class="text-button danger session-end"/);
  expect(template).toContain('(click)="sessions.end(session)"');
  expect(template).toContain('(onClick)="sessions.endOthers()"');
  expect(template).not.toMatch(/<(?:div|span|li|p)[^>]*\(click\)/);
});
