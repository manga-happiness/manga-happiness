import type { PackageCommand } from '../models/package/package-command.js';
import type { PackageOperationState } from '../models/package/package-operation-state.js';

export const packageOperationKey = (command: Pick<PackageCommand, 'operationId' | 'step'>) =>
  JSON.stringify([command.operationId, command.step]);

export const isTerminalPackageOperation = (state: PackageOperationState) => ['SUCCEEDED', 'FAILED', 'CANCELLED'].includes(state);
