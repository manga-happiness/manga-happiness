import type { JobStatus } from './downloads.models.js';

export interface RepositoryTestResult {
  extensionCount: number;
}

export interface RepositoryHeader {
  name: string;
  value: string;
}

export interface SourceRepository {
  name: string | null;
  headerNames: string[];
  authentication: 'NONE' | 'HEADERS' | 'UNAVAILABLE';
  id: string;
  url: string;
  status: 'NEVER_QUERIED' | 'CURRENT' | 'STALE' | 'ERROR';
  revision: number;
  lastSuccessAt: number | null;
  errorCode: string | null;
}

export interface SourceOffer {
  id: string;
  nsfw: boolean;
  manifestVersion: number;
  capabilities: Record<string, boolean>;
  repositoryId: string;
  catalogRevision: number;
  sourceId: string;
  name: string;
  language: string;
  version: string;
  hash: string;
  compatible: boolean;
  compatibilityError: string | null;
  newerThanInstalled: boolean;
}

export interface SourceInstallation {
  sourceId: string;
  name: string;
  language: string;
  version: string;
  revision: string;
  hash: string;
  status: string;
  errorCode: string | null;
  originKind: string;
  repositoryId: string | null;
  originUrl: string | null;
  originMissing: boolean;
  updates: SourceOffer[];
  /** The registered origin's current offer of this source, which a forced reinstall installs whatever its version. */
  reinstallOffer: SourceOffer | null;
}

export interface SourceOperation {
  id: string;
  sourceId: string;
  kind: 'INSTALL' | 'UPDATE' | 'REINSTALL' | 'UNINSTALL';
  phase: string;
  revision: number;
  targetVersion: string | null;
  errorCode: string | null;
  cancelRequested: boolean;
  blockers: { id: string; mangaTitle: string; chapterName: string; status: JobStatus }[];
  writers: string[];
  runtimeLeases: number | null;
  runtimeError: string | null;
  pendingCleanup: number;
}

export const operationTerminal = (phase: string) => ['SUCCEEDED', 'FAILED', 'CANCELLED'].includes(phase);
