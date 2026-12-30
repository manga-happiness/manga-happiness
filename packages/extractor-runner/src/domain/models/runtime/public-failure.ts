/** Failure shown outside the runner: a stable code and safe message, never upstream bodies. */
export interface PublicFailure {
  code: string;
  message: string;
  retryable: boolean;
  httpStatus?: number;
  /**
   * For `SERVER_BLOCKED`, when the source's pause of verifications ends; for `SOURCE_LIMITED`, when the site accepts the
   * action again (epoch milliseconds).
   */
  pausedUntil?: number;
}
