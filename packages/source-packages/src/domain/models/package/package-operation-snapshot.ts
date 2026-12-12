import type { PackageCommand } from './package-command.js';
import type { PackageOperationState } from './package-operation-state.js';
import type { PackageOperationResult } from './package-operation-result.js';

export interface PackageOperationSnapshot {
  operationId: string;
  sourceId: string;
  step: PackageCommand['step'];
  state: PackageOperationState;
  revision: number;
  updatedAt: number;
  result?: PackageOperationResult;
  errorCode?: string;
}
