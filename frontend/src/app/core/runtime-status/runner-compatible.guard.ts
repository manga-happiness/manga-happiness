import { inject } from '@angular/core';
import { Router } from '@angular/router';
import type { CanActivateFn } from '@angular/router';
import { RUNTIME_INCOMPATIBLE_PATH, RunnerCompatibility } from './runner-compatibility.js';

// Dependencies are injected before awaiting: the injection context ends at the first `await`.

/** Every screen redirects to the blocking page while the runner is another version. */
export const runnerCompatible: CanActivateFn = async (_route, state) => {
  const compatibility = inject(RunnerCompatibility);
  const router = inject(Router);

  await compatibility.ready();

  if (!compatibility.blocked()) {
    return true;
  }

  compatibility.remember(state.url);

  return router.parseUrl(`/${RUNTIME_INCOMPATIBLE_PATH}`);
};

/** The blocking page is only reachable while the runner is incompatible. */
export const runnerIncompatible: CanActivateFn = async () => {
  const compatibility = inject(RunnerCompatibility);
  const router = inject(Router);

  await compatibility.ready();

  return compatibility.blocked() ? true : router.parseUrl('/my-library');
};
