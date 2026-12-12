import type { SourceError } from '../../domain/models/source/source-error.js';
import type { OperationOptions } from '../../domain/models/source/operation-options.js';

export interface RecoveryCapability {
  recover<T>(error: SourceError, operation: (signal: AbortSignal) => Promise<T>, options?: OperationOptions): Promise<T>;
}
