import type { Role } from './auth.models.js';

/** A user as administrators manage it. */
export interface ManagedUser {
  id: string;
  username: string;
  role: Role;
  disabled: boolean;
  createdAt: number;
  /** Whether the account has the second factor active; never its secret or codes. */
  secondFactor: boolean;
}
