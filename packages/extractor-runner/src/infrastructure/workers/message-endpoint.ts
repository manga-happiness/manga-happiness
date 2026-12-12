import type { Transferable } from 'node:worker_threads';

/** What both a `Worker` and the worker's `parentPort` offer. */
export interface MessageEndpoint {
  postMessage(value: unknown, transfer?: readonly Transferable[]): void;
  on(event: 'message', listener: (value: unknown) => void): unknown;
}
