import type { PackageManifest } from '@manga-happiness/runtime-protocol';
import type { JsonObject } from '@manga-happiness/extractor-sdk';

/** What a worker needs to build one source instance; carries no session state or cookies. */
export interface WorkerBinding {
  /** Identity of the main-thread binding whose proxies serve this instance. */
  key: string;
  sourceId: string;
  revision: string;
  /** Directory with the revision's files, inside the read-only packages root. */
  directory: string;
  manifest: PackageManifest;
  packageVersion: number;
  preferences: JsonObject;
  /** Changes whenever the preferences change, so workers rebuild their instance. */
  preferencesVersion: number;
  session: { id: string; generation: number };
  /** Whether the main thread offers browser verification and challenge recovery for it. */
  browser: boolean;
  recovery: boolean;
}
