import type { HttpTransport } from './http-transport.js';
import type { Clock } from './clock.js';
import type { BrowserCapability } from './browser-capability.js';
import type { RecoveryCapability } from './recovery-capability.js';
import type { HttpPolicies } from './http-policies.js';
import type { JsonValue } from '../../domain/models/json/json-value.js';
import type { AcquisitionReferences } from '../stores/acquisition-references.js';
import type { SourceLogger } from './source-logger.js';

export interface SourceContext {
  sourceId?: string;
  http: HttpTransport;
  clock: Clock;
  preferences: Readonly<Record<string, JsonValue>>;
  browser?: BrowserCapability;
  recovery?: RecoveryCapability;
  /** Public correlation only; cookies and identity remain owned by the transport/runtime. */
  sessionScope?: { readonly id: string; readonly generation: number };
  references?: AcquisitionReferences;
  httpPolicies?: HttpPolicies;
  /**
   * Optional structured log of the host (since 0.7.0). Read it through `sourceLog(context)`, which
   * falls back to the console when the host does not offer it.
   */
  log?: SourceLogger;
}
