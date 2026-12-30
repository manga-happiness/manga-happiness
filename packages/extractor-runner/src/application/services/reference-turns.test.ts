import { describe, expect, it } from 'vitest';
import { ReferenceTurns } from './reference-turns.js';

describe('turns of the operations that share references', () => {
  const never = new AbortController().signal;

  /** Work that ends when the test says so, recording when it starts. */
  function gate(started: string[], name: string) {
    const { promise, resolve, reject } = Promise.withResolvers<string>();

    return {
      work: () => {
        started.push(name);

        return promise;
      },
      end: () => resolve(name),
      fail: () => reject(new Error(name)),
    };
  }

  const settle = () => new Promise((resolve) => setTimeout(resolve, 0));

  it('makes only operations with a common reference wait, also after one that fails', async () => {
    const turns = new ReferenceTurns();
    const started: string[] = [];
    const [first, second, other, free] = ['first', 'second', 'other', 'free'].map((name) => gate(started, name));
    const failing = turns.run(['a'], never, first!.work);
    const waiting = turns.run(['a', 'b'], never, second!.work);

    void turns.run(['c'], never, other!.work);
    void turns.run([], never, free!.work);
    await settle();
    expect(started).toEqual(['free', 'first', 'other']);
    first!.fail();
    await expect(failing).rejects.toThrow('first');
    await settle();
    expect(started).toEqual(['free', 'first', 'other', 'second']);
    second!.end();
    await expect(waiting).resolves.toBe('second');
  });

  it('lets one leave before its turn without letting the next one pass', async () => {
    const turns = new ReferenceTurns();
    const started: string[] = [];
    const [first, left, next] = ['first', 'left', 'next'].map((name) => gate(started, name));
    const leaving = new AbortController();

    void turns.run(['a'], never, first!.work);
    const abandoned = turns.run(['a'], leaving.signal, left!.work);
    const last = turns.run(['a'], never, next!.work);

    leaving.abort(new Error('gone'));
    await expect(abandoned).rejects.toThrow('gone');
    await settle();
    expect(started).toEqual(['first']);
    first!.end();
    next!.end();
    await expect(last).resolves.toBe('next');
    expect(started).toEqual(['first', 'next']);
  });
});
