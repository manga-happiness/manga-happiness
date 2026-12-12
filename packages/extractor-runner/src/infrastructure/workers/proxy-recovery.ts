import type { OperationOptions, RecoveryCapability, SourceError } from '@manga-happiness/extractor-sdk';
import { toThreadError } from '../../domain/services/wire-errors.js';
import type { RpcPort } from './rpc-port.js';
import type { WorkerCallbacks } from './worker-callbacks.js';

/** Challenge recovery runs on the main thread, which calls the source operation back to retry it. */
export class ProxyRecovery implements RecoveryCapability {
  constructor(
    private readonly rpc: RpcPort,
    private readonly callbacks: WorkerCallbacks,
    private readonly binding: string,
  ) {}

  async recover<T>(error: SourceError, operation: (signal: AbortSignal) => Promise<T>, options: OperationOptions = {}): Promise<T> {
    const retry = this.callbacks.register((_args, signal) => operation(signal));

    try {
      return await this.rpc.call<T>(
        'recovery.recover',
        {
          binding: this.binding,
          error: toThreadError(error),
          retry,
          ...(options.operationId ? { operationId: options.operationId } : {}),
        },
        options.signal,
      );
    } finally {
      this.callbacks.release(retry);
    }
  }
}
