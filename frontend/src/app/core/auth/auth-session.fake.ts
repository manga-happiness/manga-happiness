import { computed, signal } from '@angular/core';
import type { CurrentUser, Role } from '../api/auth.models.js';
import { roleIncludes } from '../api/auth.models.js';
import { AuthSession } from './auth-session.js';

/**
 * Test stand-in for {@link AuthSession}: a signed-in user of the given role (or nobody) whose
 * session can be ended explicitly with `endSession`. For unit tests only.
 */
export function fakeAuthSession(role: Role | null = 'admin') {
  const user = signal<CurrentUser | null>(role ? { id: 'user-1', username: 'ana', role } : null);
  const listeners = new Set<() => void>();
  const authorization = new Set<() => void>();
  const fake = {
    currentUser: user.asReadonly(),
    role: computed(() => user()?.role ?? null),
    authenticated: computed(() => user() !== null),
    hasRole: (required: Role) => roleIncludes(user()?.role, required),
    onSessionEnd: (listener: () => void) => {
      listeners.add(listener);

      return () => listeners.delete(listener);
    },
    onAuthorizationChange: (listener: () => void) => {
      authorization.add(listener);

      return () => authorization.delete(listener);
    },
    onSessionAnnouncement: () => () => undefined,
    revalidateEventsSession: async (changed: boolean) => {
      if (!changed) {
        fake.endSession();
      }
    },
    notice: signal<string | null>(null),
    noticeParams: signal<Record<string, unknown> | undefined>(undefined),
    ready: async () => (user() ? 'authenticated' : 'anonymous'),
    showNotice: (key: string, params?: Record<string, unknown>) => {
      fake.notice.set(key);
      fake.noticeParams.set(params);
    },
    clearNotice: () => {
      fake.notice.set(null);
      fake.noticeParams.set(undefined);
    },
    remembered: [] as string[],
    remember: (url: string) => fake.remembered.push(url),
    takeReturnUrl: () => '/my-library',
    refresh: async () => {},
    expire: () => fake.endSession(),
    signedOut: () => fake.endSession(),
    setRole: (next: Role) => fake.setUser({ id: 'user-1', username: 'ana', role: next }),
    setUser: (next: CurrentUser) => {
      user.set(next);

      for (const listener of authorization) {
        listener();
      }
    },
    endSession: () => {
      user.set(null);

      for (const listener of [...listeners]) {
        listener();
      }

      for (const listener of authorization) {
        listener();
      }
    },
  };

  return fake;
}

export const fakeAuthProvider = (role: Role | null = 'admin') => ({
  provide: AuthSession,
  useValue: fakeAuthSession(role),
});
