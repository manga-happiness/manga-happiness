import type { StandaloneContext } from './standalone-context.js';

export interface EphemeralStandaloneContext extends StandaloneContext {
  readonly ephemeral: true;
  readonly temporaryDirectory: string;
}
