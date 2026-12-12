import type { RunnerUpMessage } from '@manga-happiness/runtime-protocol';

/** Where use cases announce operation, session and intervention changes to the backend. */
export interface RuntimeEventPublisher {
  publish(message: Extract<RunnerUpMessage, { t: 'operation' | 'session' | 'intervention' }>): void;
}
