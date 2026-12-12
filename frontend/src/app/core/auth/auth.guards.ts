import { inject } from '@angular/core';
import { Router } from '@angular/router';
import type { CanActivateFn } from '@angular/router';
import type { Role } from '../api/auth.models.js';
import { AuthSession, LOGIN_PATH, SETUP_PATH } from './auth-session.js';

// Dependencies are injected before awaiting: the injection context ends at the first `await`.

/** The first-run setup is reachable only while no user exists. */
export const setupRequired: CanActivateFn = async () => {
  const auth = inject(AuthSession);
  const router = inject(Router);
  const status = await auth.ready();

  if (status === 'setup-required') {
    return true;
  }

  return router.parseUrl(status === 'authenticated' ? '/my-library' : `/${LOGIN_PATH}`);
};

/** Sign-in is for signed-out people of a configured installation. */
export const anonymousOnly: CanActivateFn = async () => {
  const auth = inject(AuthSession);
  const router = inject(Router);
  const status = await auth.ready();

  if (status === 'setup-required') {
    return router.parseUrl(`/${SETUP_PATH}`);
  }

  if (status === 'authenticated') {
    return router.parseUrl(auth.takeReturnUrl());
  }

  return true;
};

/** Every internal screen needs a session; the requested screen is shown again after sign-in. */
export const authenticated: CanActivateFn = async (_route, state) => {
  const auth = inject(AuthSession);
  const router = inject(Router);
  const status = await auth.ready();

  if (status === 'authenticated') {
    return true;
  }

  if (status === 'setup-required') {
    return router.parseUrl(`/${SETUP_PATH}`);
  }

  auth.remember(state.url);

  return router.parseUrl(`/${LOGIN_PATH}`);
};

/** A screen the role cannot open shows the library with a translated message instead. */
export function minimumRole(role: Role): CanActivateFn {
  return async () => {
    const auth = inject(AuthSession);
    const router = inject(Router);

    await auth.ready();

    if (auth.hasRole(role)) {
      return true;
    }

    auth.showNotice('auth.roleUnavailable');

    return router.parseUrl('/my-library');
  };
}
