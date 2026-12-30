import { expect, it } from 'vitest';
import type { ChallengeSolver } from '../../../core/api/runner.models.js';
import { refusedSolver, solverDrafts, solversToSave, withScope, withService } from './challenge-solvers.js';

const solver = (values: Partial<ChallengeSolver> = {}): ChallengeSolver => ({
  id: 'flare',
  name: 'FlareSolverr',
  url: 'http://flaresolverr:8191/v1',
  enabled: true,
  timeoutSeconds: 60,
  service: 'TRAWL',
  scopes: ['CHALLENGES', 'PAGES', 'SITE_CHECKS'],
  ...values,
});

it('saves the solvers in the order shown, trimmed and without the row keys', () => {
  const drafts = solverDrafts([solver(), solver({ id: null, name: ' trawl ', url: ' http://trawl:8191 ' })]);

  expect(new Set(drafts.map(({ key }) => key)).size).toBe(2);
  expect(solversToSave([drafts[1]!, drafts[0]!])).toEqual([solver({ id: null, name: 'trawl', url: 'http://trawl:8191' }), solver()]);
});

it('accepts an empty list and names the first entry the server would refuse', () => {
  const second = solver({ id: 'trawl', name: 'trawl', url: 'http://trawl:8191' });

  expect(refusedSolver([])).toBeNull();
  expect(refusedSolver([solver(), second])).toBeNull();

  for (const [values, code] of [
    [{ name: '' }, 'INVALID_SOLVER_NAME'],
    [{ url: '' }, 'INVALID_SOLVER_URL'],
    [{ url: 'trawl:8191' }, 'INVALID_SOLVER_URL'],
    [{ url: 'http://user:pass@trawl:8191' }, 'INVALID_SOLVER_URL'],
    [{ timeoutSeconds: 9 }, 'INVALID_SOLVER_TIMEOUT'],
    [{ timeoutSeconds: 60.5 }, 'INVALID_SOLVER_TIMEOUT'],
    [{ scopes: [] }, 'INVALID_SOLVER_SCOPE'],
    [{ scopes: ['PAGES', 'SITE_CHECKS'] }, 'INVALID_SOLVER_SCOPE'],
    [{ service: 'FLARESOLVERR', scopes: ['CHALLENGES', 'SITE_CHECKS'] }, 'INVALID_SOLVER_SCOPE'],
    [{ name: 'flaresolverr' }, 'DUPLICATE_SOLVER'],
    // Another path of the same server is the same solver.
    [{ url: 'http://FLARESOLVERR:8191' }, 'DUPLICATE_SOLVER'],
  ] as [Partial<ChallengeSolver>, string][]) {
    expect(refusedSolver([solver(), { ...second, ...values }]), JSON.stringify(values)).toEqual({
      index: 1,
      error: `runner.errors.${code}`,
    });
  }
});

it('keeps the uses a type has when the type changes', () => {
  const trawl = solver();

  expect(withService(trawl, 'FLARESOLVERR')).toEqual({ service: 'FLARESOLVERR', scopes: ['CHALLENGES', 'PAGES'] });
  expect(withService(solver({ scopes: ['CHALLENGES', 'SITE_CHECKS'] }), 'FLARESOLVERR').scopes).toEqual(['CHALLENGES']);
  // Whoever says that a saved solver is a trawl wants what only a trawl does.
  expect(withService(solver({ service: 'FLARESOLVERR', scopes: ['CHALLENGES'] }), 'TRAWL')).toEqual({
    service: 'TRAWL',
    scopes: ['CHALLENGES', 'SITE_CHECKS'],
  });
});

it('turns the pages off with the challenges they depend on, and keeps the order of the uses', () => {
  expect(withScope(solver(), 'CHALLENGES', false)).toEqual(['SITE_CHECKS']);
  expect(withScope(solver({ scopes: ['SITE_CHECKS'] }), 'CHALLENGES', true)).toEqual(['CHALLENGES', 'SITE_CHECKS']);
  expect(withScope(solver(), 'PAGES', false)).toEqual(['CHALLENGES', 'SITE_CHECKS']);
  expect(withScope(solver({ scopes: ['CHALLENGES'] }), 'PAGES', true)).toEqual(['CHALLENGES', 'PAGES']);
});
