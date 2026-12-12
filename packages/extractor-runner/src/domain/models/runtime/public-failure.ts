/** Failure shown outside the runner: a stable code and safe message, never upstream bodies. */
export interface PublicFailure {
  code: string;
  message: string;
  retryable: boolean;
  httpStatus?: number;
}
