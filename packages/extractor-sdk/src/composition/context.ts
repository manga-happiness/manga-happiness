import type { SourceContext } from '../application/ports/source-context.js';
import { DefaultHttpTransport } from '../infrastructure/http/default-http-transport.js';
import { systemClock } from '../infrastructure/time/system-clock.js';
import { assertJson } from '../domain/services/json-values.js';
import { MemoryAcquisitionReferences } from '../infrastructure/cache/memory-acquisition-references.js';
import { ContextHttpPolicies } from '../infrastructure/http/context-http-policies.js';

/** Every factory call gets its own context; callers can replace every dependency. */
export function createDefaultContext(overrides: Partial<SourceContext> = {}): SourceContext {
  const clock = overrides.clock ?? systemClock;

  assertJson(overrides.preferences ?? {});
  const context: SourceContext = {
    http: overrides.http ?? new DefaultHttpTransport({ clock }),
    clock,
    preferences: structuredClone(overrides.preferences ?? {}),
    references: overrides.references ?? new MemoryAcquisitionReferences(clock),
    httpPolicies: overrides.httpPolicies ?? new ContextHttpPolicies(),
  };

  if (overrides.browser) {
    context.browser = overrides.browser;
  }

  if (overrides.sourceId) {
    context.sourceId = overrides.sourceId;
  }

  if (overrides.recovery) {
    context.recovery = overrides.recovery;
  }

  if (overrides.log) {
    context.log = overrides.log;
  }

  const id = crypto.randomUUID();

  context.sessionScope = overrides.sessionScope ?? {
    id,
    get generation() {
      return context.http instanceof DefaultHttpTransport ? context.http.session.generation : 1;
    },
  };

  return context;
}
