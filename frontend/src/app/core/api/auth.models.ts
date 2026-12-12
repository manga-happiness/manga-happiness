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
