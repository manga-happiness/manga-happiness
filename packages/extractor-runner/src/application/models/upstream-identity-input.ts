import type { JsonObject } from '@manga-happiness/runtime-protocol';

/** Validated input of an `upstream-identity` command. */
export interface UpstreamIdentityInput {
  mode: 'offline' | 'online';
  direction: 'toLocal' | 'toUpstream';
  /** Tachiyomi/Mihon source ID of the works `toLocal` converts; level 4.1 and later. */
  upstreamSourceId?: string;
  works: (JsonObject & { key: string })[];
}
