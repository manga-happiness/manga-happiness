import type { SourceBinding } from '../models/source-binding.js';

/** Opens the main-thread binding of a loaded source revision. */
export interface SourceBindings {
  open(sourceId: string, revision: string): Promise<SourceBinding>;
  binding(key: string): SourceBinding | undefined;
}
