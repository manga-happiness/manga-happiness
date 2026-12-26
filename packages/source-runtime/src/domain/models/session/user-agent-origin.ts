/**
 * Where a session's User-Agent comes from: `SHARED` with the challenge browser, the source's `OWN`, set by an
 * administrator, or that of the `SOLVER` whose solution the session uses.
 */
export type UserAgentOrigin = 'SHARED' | 'OWN' | 'SOLVER';
