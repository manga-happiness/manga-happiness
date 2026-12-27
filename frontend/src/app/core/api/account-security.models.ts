/** One of the signed-in user's own sessions; `id` is its public identifier, never the token. */
export interface ActiveSession {
  id: string;
  createdAt: number;
  lastUsedAt: number;
  /** The User-Agent the browser reported, as received. */
  userAgent: string | null;
  clientAddress: string | null;
  current: boolean;
}

export interface SecondFactorStatus {
  active: boolean;
  recoveryCodesLeft: number;
}

/**
 * A second factor waiting for its first code: the secret and its `otpauth://` URI, answered only
 * here. Neither is ever logged nor kept after the activation flow.
 */
export interface SecondFactorSetup {
  secret: string;
  uri: string;
  expiresAt: number;
}

/** Recovery codes, shown once when they are created. */
export interface RecoveryCodes {
  codes: string[];
}
