import '@angular/compiler';
import { Injector, runInInjectionContext, type InputSignal, type ModelSignal } from '@angular/core';
import { SIGNAL } from '@angular/core/primitives/signals';
import { readFileSync } from 'node:fs';
import { expect, it } from 'vitest';
import type { ChallengeSolverDraft } from '../data-access/challenge-solvers.js';
import { ChallengeSolverList } from './challenge-solver-list.js';

interface List {
  solvers: ModelSignal<ChallengeSolverDraft[]>;
  severalSolvers: InputSignal<boolean | null>;
  full(): boolean;
  unused(): boolean;
  olderRunner(): boolean;
  add(): void;
  move(from: number, to: number): void;
  remove(key: string): void;
  update(key: string, patch: Partial<ChallengeSolverDraft>): void;
}

interface InputNode {
  applyValueToInputSignal(node: InputNode, value: unknown): void;
}

const solver = (id: string, enabled = true): ChallengeSolverDraft => ({
  key: id,
  id,
  name: id,
  url: `http://${id}:8191`,
  enabled,
  timeoutSeconds: 60,
});

function list(...solvers: ChallengeSolverDraft[]): List {
  const component = runInInjectionContext(Injector.create({ providers: [] }), () => new ChallengeSolverList()) as unknown as List;

  component.solvers.set(solvers);

  return component;
}

it('adds, edits, moves and removes solvers in the draft only', () => {
  const component = list(solver('flare'), solver('trawl'));

  component.move(1, 0);
  component.update('flare', { enabled: false });
  component.add();
  expect(component.solvers().map(({ id, enabled }) => [id, enabled])).toEqual([
    ['trawl', true],
    ['flare', false],
    [null, true],
  ]);
  // Moves past the ends change nothing.
  component.move(0, -1);
  component.move(2, 3);
  component.remove('trawl');
  expect(component.solvers().map(({ id }) => id)).toEqual(['flare', null]);
});

it('stops adding at eight and says when no solver is used', () => {
  const component = list();

  expect(component.unused()).toBe(true);

  for (let index = 0; index < 10; index++) component.add();

  expect(component.solvers()).toHaveLength(8);
  expect(component.full()).toBe(true);
  expect(new Set(component.solvers().map(({ key }) => key)).size).toBe(8);
  expect(component.unused()).toBe(false);
  expect(list(solver('flare', false)).unused()).toBe(true);
});

it('warns about an older runner only when it would leave a solver out', () => {
  const component = list(solver('flare'), solver('trawl'));
  const node = (component.severalSolvers as unknown as Record<symbol, InputNode>)[SIGNAL]!;
  const running = (several: boolean | null) => node.applyValueToInputSignal(node, several);

  running(true);
  expect(component.olderRunner()).toBe(false);
  running(null);
  expect(component.olderRunner()).toBe(false);
  running(false);
  expect(component.olderRunner()).toBe(true);
  component.update('trawl', { enabled: false });
  expect(component.olderRunner()).toBe(false);
});

it('moves solvers by keyboard buttons and shows the reason next to the refused one', () => {
  const template = readFileSync(new URL('./challenge-solver-list.html', import.meta.url), 'utf8');

  expect(template).toContain('(onClick)="move(index, index - 1)"');
  expect(template).toContain('(onClick)="move(index, index + 1)"');
  expect(template).toMatch(/@if \(entry\.index === index\) \{\s*<p class="notice error m-0" role="alert">/);
});
