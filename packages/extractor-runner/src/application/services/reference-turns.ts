/**
 * Gives turns to the operations that use the same private references. Each operation works on a copy of them and hands
 * back what it changed, so two at once would both start from the same state: a site that gives the address of one page
 * at a time would be asked twice for an address that works once.
 */
export class ReferenceTurns {
  private last = new Map<string, Promise<unknown>>();

  /** Runs [work] once every earlier operation with any of [references] has ended, or fails when [signal] aborts first. */
  async run<T>(references: readonly string[], signal: AbortSignal, work: () => Promise<T>): Promise<T> {
    if (!references.length) {
      return work();
    }

    const earlier = Promise.all(references.flatMap((reference) => this.last.get(reference) ?? []));
    const { promise: ended, resolve: end } = Promise.withResolvers<void>();
    // Whoever comes next also waits for the earlier ones, even when this operation leaves before its turn.
    const turn = Promise.all([earlier, ended]);

    for (const reference of references) {
      this.last.set(reference, turn);
    }

    void turn.then(() => {
      for (const reference of references) {
        if (this.last.get(reference) === turn) {
          this.last.delete(reference);
        }
      }
    });

    try {
      await unlessAborted(earlier, signal);

      return await work();
    } finally {
      end();
    }
  }
}

async function unlessAborted(promise: Promise<unknown>, signal: AbortSignal): Promise<void> {
  signal.throwIfAborted();
  const { promise: aborted, reject } = Promise.withResolvers<never>();
  const abort = () => reject(signal.reason);

  signal.addEventListener('abort', abort, { once: true });

  try {
    await Promise.race([promise, aborted]);
  } finally {
    signal.removeEventListener('abort', abort);
  }
}
