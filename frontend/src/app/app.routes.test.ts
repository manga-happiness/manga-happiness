import '@angular/compiler';
import { Injector, runInInjectionContext } from '@angular/core';
import { Router, UrlTree } from '@angular/router';
import type { ActivatedRouteSnapshot, CanActivateFn, RedirectFunction, Route, RouterStateSnapshot } from '@angular/router';
import { describe, expect, it, vi } from 'vitest';
import { routes } from './app.routes.js';
import type { Role } from './core/api/auth.models.js';
import { RuntimeApi } from './core/api/runtime-api.js';
import { authenticated } from './core/auth/auth.guards.js';
import { AuthSession } from './core/auth/auth-session.js';
import { fakeAuthSession } from './core/auth/auth-session.fake.js';
import { runnerCompatible } from './core/runtime-status/runner-compatible.guard.js';
import { RUNTIME_INCOMPATIBLE_PATH, RunnerCompatibility } from './core/runtime-status/runner-compatibility.js';

/** Every leaf route with its full path and the guards from the root down to it. */
function leaves(list: Route[], prefix = '', guards: CanActivateFn[] = []): { path: string; guards: CanActivateFn[] }[] {
  return list
    .filter((route) => route.redirectTo === undefined)
    .flatMap((route) => {
      const path = [prefix, route.path].filter(Boolean).join('/');
      const chain = [...guards, ...((route.canActivateChild ?? []) as CanActivateFn[]), ...((route.canActivate ?? []) as CanActivateFn[])];

      return route.children ? leaves(route.children, path, chain) : [{ path, guards: chain }];
    });
}

const minimum: Record<string, Role | null> = {
  setup: null,
  login: null,
  [RUNTIME_INCOMPATIBLE_PATH]: 'reader',
  'my-library': 'reader',
  history: 'reader',
  updates: 'reader',
  'my-categories': 'reader',
  'server-library': 'curator',
  'my-library/mihon/import': 'reader',
  'my-library/mihon/export': 'reader',
  'server-library/mihon/import': 'curator',
  'manga/:sourceId/:mangaId': 'reader',
  account: 'reader',
  preferences: 'reader',
  'trackers/callback/:provider': 'reader',
  'read/:sourceId/:mangaId/:chapterId': 'reader',
  'sources/installed': 'curator',
  'sources/search': 'curator',
  'sources/repositories': 'admin',
  'search/:sourceId/:mangaId': 'curator',
  downloads: 'curator',
  'server-categories': 'curator',
  'import/chapters': 'curator',
  'import/chapters/:id': 'curator',
  interventions: 'curator',
  'interventions/:id': 'curator',
  'interventions/:id/browser': 'curator',
  'library-update-errors': 'curator',
  settings: 'admin',
  users: 'admin',
  logs: 'admin',
  restore: 'admin',
};

function harness(role: Role | null, compatibility: 'COMPATIBLE' | 'INCOMPATIBLE') {
  const auth = fakeAuthSession(role);
  const api = {
    compatibility: vi.fn(async () => ({ state: compatibility, code: 'RUNNER_VERSION' })),
  };
  const router = {
    url: '/',
    navigateByUrl: vi.fn(async () => true),
    parseUrl: (target: string) => Object.assign(new UrlTree(), { target }),
  };
  const injector = Injector.create({
    providers: [
      RunnerCompatibility,
      { provide: AuthSession, useValue: auth },
      { provide: RuntimeApi, useValue: api },
      { provide: Router, useValue: router },
    ],
  });
  /** Runs the guards in order like nested routes do; the first refusal decides. */
  const open = async (path: string) => {
    const route = leaves(routes).find((leaf) => leaf.path === path)!;

    for (const guard of route.guards) {
      const result = await runInInjectionContext(injector, () =>
        guard({} as ActivatedRouteSnapshot, { url: `/${path}` } as RouterStateSnapshot),
      );

      if (result !== true) {
        return (result as UrlTree & { target: string }).target;
      }
    }

    return true;
  };

  return { open, api, auth };
}

describe('application routes', () => {
  it('redirects the entry to Sources and legacy search links to the search tab with their parameters', () => {
    const findRedirect = (list: Route[], path: string): RedirectFunction | undefined => {
      for (const route of list) {
        if (route.path === path && typeof route.redirectTo === 'function') {
          return route.redirectTo;
        }

        const nested = route.children && findRedirect(route.children, path);

        if (nested) {
          return nested;
        }
      }

      return undefined;
    };
    const target = new UrlTree();
    const createUrlTree = vi.fn(() => target);
    const injector = Injector.create({ providers: [{ provide: Router, useValue: { createUrlTree } }] });
    const queryParams = { source: 'pt.source', query: 'Wire', page: '2' };

    for (const path of ['sources', 'search']) {
      const redirect = findRedirect(routes, path);

      expect(redirect).toBeTypeOf('function');
      expect(runInInjectionContext(injector, () => redirect?.({ queryParams, fragment: null } as Parameters<RedirectFunction>[0]))).toBe(
        target,
      );
      expect(createUrlTree).toHaveBeenLastCalledWith(['/sources', 'search'], { queryParams });
    }
  });

  it('declares a minimum role for every screen and keeps sign-in outside the runner check', () => {
    const all = leaves(routes).filter((leaf) => !leaf.path.includes('**') && leaf.path !== '');

    expect(all.map((leaf) => leaf.path).sort()).toEqual(Object.keys(minimum).sort());

    for (const leaf of all) {
      const auth = leaf.guards.indexOf(authenticated);
      const runner = leaf.guards.indexOf(runnerCompatible);

      if (minimum[leaf.path] === null) {
        expect(auth).toBe(-1);
      } else {
        expect(auth).toBe(0);
      }

      if (runner >= 0) {
        expect(runner).toBeGreaterThan(auth);
      }
    }
  });

  it('opens exactly the screens each role allows', async () => {
    const order: Role[] = ['reader', 'curator', 'admin'];

    for (const role of order) {
      const { open } = harness(role, 'COMPATIBLE');

      for (const [path, required] of Object.entries(minimum)) {
        if (required === null || path === RUNTIME_INCOMPATIBLE_PATH) {
          continue;
        }

        const allowed = order.indexOf(role) >= order.indexOf(required);

        expect([role, path, await open(path)]).toEqual([role, path, allowed ? true : '/my-library']);
      }
    }
  });

  it('applies the incompatible runner block only after sign-in', async () => {
    const signedOut = harness(null, 'INCOMPATIBLE');

    expect(await signedOut.open('login')).toBe(true);
    expect(await signedOut.open('setup')).toBe('/login');
    expect(await signedOut.open('downloads')).toBe('/login');
    expect(signedOut.api.compatibility).not.toHaveBeenCalled();

    const signedIn = harness('curator', 'INCOMPATIBLE');

    expect(await signedIn.open('downloads')).toBe(`/${RUNTIME_INCOMPATIBLE_PATH}`);
    expect(await signedIn.open(RUNTIME_INCOMPATIBLE_PATH)).toBe(true);
    expect(signedIn.api.compatibility).toHaveBeenCalled();
  });
});
