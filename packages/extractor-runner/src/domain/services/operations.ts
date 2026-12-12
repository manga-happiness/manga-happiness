/** Operation states after which a record only waits for its retention to end. */
export const isTerminalOperationState = (state: string) =>
  ['SUCCEEDED', 'FAILED', 'CANCELLED', 'EXPIRED', 'STREAMED', 'STREAM_FAILED'].includes(state);

/** Intervention states that no longer block operations and expire after the retention. */
export const isSettledInterventionState = (state: string) => ['RESOLVED', 'EXPIRED', 'CANCELLED', 'BROWSER_LOST'].includes(state);

/** Deterministic JSON of an operation command, used to detect a reused operation ID. */
export function canonicalCommand(value: unknown): string {
  if (Array.isArray(value)) {
    return '[' + value.map(canonicalCommand).join(',') + ']';
  }

  if (value && typeof value === 'object') {
    return (
      '{' +
      Object.entries(value)
        .sort(([a], [b]) => a.localeCompare(b))
        .map(([k, v]) => JSON.stringify(k) + ':' + canonicalCommand(v))
        .join(',') +
      '}'
    );
  }

  return JSON.stringify(value);
}

/** Whether a command runs `upstreamIdentity` without network, browser or session. */
export const isOfflineIdentity = (command: { method: string; input: Record<string, unknown> }) =>
  command.method === 'upstream-identity' && command.input.mode === 'offline';
