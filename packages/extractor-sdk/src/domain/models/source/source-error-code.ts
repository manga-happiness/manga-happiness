export type SourceErrorCode =
  | 'INCOMPATIBLE_SOURCE_CONTRACT'
  | 'INVALID_SOURCE_MANIFEST'
  | 'INVALID_SOURCE_PACKAGE'
  | 'DISTRIBUTION_MIGRATION_RETRY_REQUIRED'
  | 'INVALID_SOURCE_INDEX'
  | 'SOURCE_OPERATION_CONFLICT'
  | 'STALE_SOURCE_REVISION'
  | 'SOURCE_PACKAGE_OPERATION_NOT_FOUND'
  | 'SOURCE_VERSION_NOT_NEWER'
  | 'INVALID_ARGUMENT'
  | 'OPERATION_RESULT_EXPIRED'
  | 'INVALID_FILTER'
  | 'INVALID_PREFERENCE'
  | 'UNSUPPORTED_CAPABILITY'
  | 'IDENTITY_CONFLICT'
  | 'STALE_SESSION'
  | 'HTTP_ERROR'
  | 'CHALLENGE'
  | 'READER_VERIFICATION_REQUIRED'
  | 'INVALID_IMAGE'
  | 'COVER_NOT_FOUND'
  | 'INVALID_RESPONSE'
  | 'INTERVENTION_REQUIRED'
  | 'INTERVENTION_EXPIRED'
  | 'BROWSER_FAILED'
  | 'BROWSER_UNAVAILABLE'
  | 'BROWSER_LOST'
  | 'CHALLENGE_SOLVER_TIMEOUT'
  /**
   * The site lets a browser in without a challenge but keeps challenging the server's requests, so solving a
   * verification does not help; retryable, with `pausedUntil` while the source pauses its verifications.
   */
  | 'SERVER_BLOCKED'
  | 'CHALLENGE_REPLAY_BLOCKED'
  /**
   * The site makes this visitor wait before it accepts the action again (since SDK 1.3.0), with `pausedUntil` in
   * epoch milliseconds when the site says until when. It opens no verification: nobody could pass it.
   */
  | 'SOURCE_LIMITED'
  | 'CANCELLED';
