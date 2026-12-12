import '@angular/compiler';
import { Injector, runInInjectionContext } from '@angular/core';
import { Router, UrlTree } from '@angular/router';
import type { ActivatedRouteSnapshot, RouterStateSnapshot } from '@angular/router';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { RuntimeApi } from '../api/runtime-api.js';
import { fakeAuthProvider, fakeAuthSession } from '../auth/auth-session.fake.js';
import { AuthSession } from '../auth/auth-session.js';
import type { RuntimeCompatibility } from '../api/runtime.models.js';
import { COMPATIBILITY_INTERVAL_MS, RunnerCompatibility } from './runner-compatibility.js';
import { runnerCompatible, runnerIncompatible } from './runner-compatible.guard.js';

afterEach(() => {
  vi.useRealTimers();
});

function setup(initial: RuntimeCompatibility | Error) {
  let answer: RuntimeCompatibility | Error = initial;
  const api = {
    compatibility: vi.fn(async () => {
      if (answer instanceof Error) {
        throw answer;
      }

      return answer;
    }),
  };
  const router = {
    url: '/search?query=Wire',
    navigateByUrl: vi.fn(async (url: string) => {
      router.url = url;

      return true;
    }),
    parseUrl: (url: string) => Object.assign(new UrlTree(), { target: url }),
  };
  const injector = Injector.create({
    providers: [RunnerCompatibility, fakeAuthProvider(), { provide: RuntimeApi, useValue: api }, { provide: Router, useValue: router }],
  });
  const guard = (fn: typeof runnerCompatible, url = '/my-library') =>
    runInInjectionContext(injector, () => fn({} as ActivatedRouteSnapshot, { url } as RouterStateSnapshot)) as Promise<
      boolean | (UrlTree & { target: string })
    >;

  return {
    api,
    router,
    injector,
    guard,
    compatibility: injector.get(RunnerCompatibility),
    answer: (value: RuntimeCompatibility | Error) => {
      answer = value;
    },
  };
}

const incompatible = { state: 'INCOMPATIBLE', code: 'RUNNER_CONTRACT_VIOLATION' } as const;

describe('runner compatibility', () => {
  it('lets every screen open while the runner is compatible or merely unavailable', async () => {
    for (const state of ['COMPATIBLE', 'STOPPED', 'UNAVAILABLE'] as const) {
      const { guard, injector, compatibility } = setup({ state });

      try {
        expect(await guard(runnerCompatible)).toBe(true);
        expect(compatibility.blocked()).toBe(false);
        expect(await guard(runnerIncompatible)).toMatchObject({ target: '/my-library' });
      } finally {
        injector.destroy();
      }
    }
  });

  it('redirects every screen to the blocking page while the runner is another version', async () => {
    const { guard, injector, compatibility } = setup(incompatible);

    try {
      expect(await guard(runnerCompatible, '/downloads')).toMatchObject({
        target: '/runtime-incompatible',
      });
      expect(await guard(runnerCompatible, '/settings')).toMatchObject({
        target: '/runtime-incompatible',
      });
      expect(compatibility.blocked()).toBe(true);
      expect(compatibility.code()).toBe('RUNNER_CONTRACT_VIOLATION');
      expect(await guard(runnerIncompatible)).toBe(true);
    } finally {
      injector.destroy();
    }
  });

  it('checks once per page load and stops when the runner is compatible or merely unavailable', async () => {
    vi.useFakeTimers();

    for (const state of ['COMPATIBLE', 'STOPPED', 'UNAVAILABLE'] as const) {
      const { compatibility, api, injector } = setup({ state });

      try {
        await compatibility.ready();
        await compatibility.ready();
        await vi.advanceTimersByTimeAsync(COMPATIBILITY_INTERVAL_MS * 5);
        expect(api.compatibility).toHaveBeenCalledTimes(1);
      } finally {
        injector.destroy();
      }
    }
  });

  it('keeps checking only while blocked and returns to the screen once compatible', async () => {
    vi.useFakeTimers();
    const { compatibility, router, answer, api, injector } = setup(incompatible);

    try {
      await compatibility.ready();
      router.url = '/runtime-incompatible';
      compatibility.remember('/search?query=Wire');
      await vi.advanceTimersByTimeAsync(COMPATIBILITY_INTERVAL_MS);
      expect(api.compatibility).toHaveBeenCalledTimes(2);
      answer({ state: 'COMPATIBLE' });
      await vi.advanceTimersByTimeAsync(COMPATIBILITY_INTERVAL_MS);
      expect(router.navigateByUrl).toHaveBeenLastCalledWith('/search?query=Wire', {
        replaceUrl: true,
      });
      await vi.advanceTimersByTimeAsync(COMPATIBILITY_INTERVAL_MS * 5);
      expect(api.compatibility).toHaveBeenCalledTimes(3);
    } finally {
      injector.destroy();
    }
  });

  it('keeps checking while the backend cannot answer, until it does', async () => {
    vi.useFakeTimers();
    const { compatibility, answer, api, injector } = setup(new Error('offline'));

    try {
      await compatibility.ready();
      await vi.advanceTimersByTimeAsync(COMPATIBILITY_INTERVAL_MS);
      expect(api.compatibility).toHaveBeenCalledTimes(2);
      answer({ state: 'COMPATIBLE' });
      await vi.advanceTimersByTimeAsync(COMPATIBILITY_INTERVAL_MS * 5);
      expect(api.compatibility).toHaveBeenCalledTimes(3);
      expect(compatibility.blocked()).toBe(false);
    } finally {
      injector.destroy();
    }
  });

  it('returns to the screen requested while blocked, never to an external destination', async () => {
    const { compatibility, router, answer, guard, injector } = setup(incompatible);

    try {
      router.url = '/runtime-incompatible';
      await guard(runnerCompatible, '/downloads');
      compatibility.remember('//evil.test/path');
      answer({ state: 'COMPATIBLE' });
      await compatibility.check();
      expect(router.navigateByUrl).toHaveBeenLastCalledWith('/downloads', { replaceUrl: true });
    } finally {
      injector.destroy();
    }
  });

  it('keeps the last known state when the backend cannot answer', async () => {
    const { compatibility, answer, injector } = setup(incompatible);

    try {
      await compatibility.ready();
      answer(new Error('offline'));
      await compatibility.check();
      expect(compatibility.blocked()).toBe(true);
      expect(compatibility.checking()).toBe(false);
    } finally {
      injector.destroy();
    }
  });
});

it('checks again after the next sign-in once the session ended', async () => {
  const api = { compatibility: vi.fn(async () => ({ state: 'COMPATIBLE' as const, code: null })) };
  const auth = fakeAuthSession('reader');
  const injector = Injector.create({
    providers: [
      RunnerCompatibility,
      { provide: AuthSession, useValue: auth },
      { provide: RuntimeApi, useValue: api },
      { provide: Router, useValue: { url: '/my-library', navigateByUrl: vi.fn() } },
    ],
  });
  const compatibility = injector.get(RunnerCompatibility);

  await compatibility.ready();
  await compatibility.ready();
  expect(api.compatibility).toHaveBeenCalledOnce();
  auth.endSession();
  await compatibility.ready();
  expect(api.compatibility).toHaveBeenCalledTimes(2);
  injector.destroy();
});
