import type { LocalWork } from '../catalog/local-work.js';
import type { LocalWorkMatch } from '../catalog/local-work-match.js';
import type { UpstreamWork } from '../catalog/upstream-work.js';
import type { UpstreamWorkMatch } from '../catalog/upstream-work-match.js';
import type { OperationOptions } from './operation-options.js';

export interface UpstreamIdentity {
  /**
   * Converts works of one backup source. `upstreamSourceId` is the Tachiyomi/Mihon source ID
   * of those works, the primary ID or an accepted one, so a source can read the URL layout of an older version.
   * Hosts that cannot pass it omit it.
   */
  toLocal(input: { works: UpstreamWork[]; upstreamSourceId?: string }, options?: OperationOptions): Promise<{ works: LocalWorkMatch[] }>;
  toUpstream(input: { works: LocalWork[] }, options?: OperationOptions): Promise<{ works: UpstreamWorkMatch[] }>;
}
