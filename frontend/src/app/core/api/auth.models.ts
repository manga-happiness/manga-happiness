/** Fixed roles ordered `reader < curator < admin`. */
export type Role = 'reader' | 'curator' | 'admin';

export const ROLES: readonly Role[] = ['reader', 'curator', 'admin'];

/** The signed-in user; never carries a password or session token. */
export interface CurrentUser {
  id: string;
  username: string;
  role: Role;
}

export interface SetupStatus {
  required: boolean;
}

/** Passwords need at least this many characters; the strength meter never blocks submission. */
export const PASSWORD_MIN_LENGTH = 6;
export const PASSWORD_MAX_LENGTH = 256;

/** Same rule as the backend: 1 to 64 letters, digits, `.`, `_` or `-` once trimmed. */
export const USERNAME_PATTERN = /^[A-Za-z0-9._-]{1,64}$/;

export function validUsername(value: string) {
  return USERNAME_PATTERN.test(value.trim());
}

export function validPassword(value: string) {
  const length = [...value].length;

  return length >= PASSWORD_MIN_LENGTH && length <= PASSWORD_MAX_LENGTH;
}

export function roleIncludes(role: Role | null | undefined, required: Role) {
  return !!role && ROLES.indexOf(role) >= ROLES.indexOf(required);
}

/** The answer to a correct password of an account with a second factor: the code step comes next. */
export interface SecondFactorStep {
  step: 'second-factor';
}

/** A sign-in answers the signed-in user, or asks for the code step. */
export type SignInResult = CurrentUser | SecondFactorStep;

export function needsSecondFactor(result: SignInResult): result is SecondFactorStep {
  return 'step' in result && result.step === 'second-factor';
}

/** A completed code step; after a recovery code, how many unused ones the account still has. */
export interface SecondFactorSignIn {
  user: CurrentUser;
  recoveryCodesLeft?: number | null;
}

/** Proof of the second factor: a code of the authenticator app or a recovery code. */
export type SecondFactorProof = { code: string } | { recoveryCode: string };

/** Recovery codes left at or below which the interface suggests generating new ones. */
export const FEW_RECOVERY_CODES = 3;

/** The 6 digits of an authenticator app, ignoring spaces; null when it is not a code. */
export function appCode(value: string): string | null {
  const digits = value.replace(/\s+/g, '');

  return /^\d{6}$/.test(digits) ? digits : null;
}
