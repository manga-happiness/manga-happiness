import { CookieJar } from 'tough-cookie';
import type { SessionIdentity } from '../../domain/models/http/session-identity.js';

export interface SerializedSession {
  version: 1;
  identity: SessionIdentity;
  generation: number;
  revision: number;
  cookies: NonNullable<ReturnType<CookieJar['serializeSync']>>;
}
