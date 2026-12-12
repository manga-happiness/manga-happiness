import type { Transferable } from 'node:worker_threads';

/** A reply value plus the buffers moved (not copied) to the other thread. */
export class Transfer<T> {
  constructor(
    readonly value: T,
    readonly transfer: readonly Transferable[],
  ) {}
}
