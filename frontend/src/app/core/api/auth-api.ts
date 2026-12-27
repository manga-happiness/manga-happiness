import { HttpClient, HttpContext, HttpContextToken } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type { CurrentUser, SecondFactorProof, SecondFactorSignIn, SetupStatus, SignInResult } from './auth.models.js';
import { request } from './http-request.js';

export const AUTH_STATUS_CHECK = new HttpContextToken(() => false);

/**
 * First-run setup, sign-in/out and the signed-in user's own account. The session token travels
 * only in an HttpOnly cookie, so it is never readable here.
 */
@Injectable({ providedIn: 'root' })
export class AuthApi {
  private readonly http = inject(HttpClient);

  setupStatus(context?: HttpContext) {
    return request(this.http.get<SetupStatus>('api/setup', context ? { context } : undefined));
  }

  setup(username: string, password: string) {
    return request(this.http.post<CurrentUser>('api/setup', { username, password }));
  }

  /** Signs in, or asks for the code step of an account with a second factor (no session exists yet). */
  login(username: string, password: string) {
    return request(this.http.post<SignInResult>('api/auth/login', { username, password }));
  }

  /** Completes the code step started by a correct password, with a code of the app or a recovery code. */
  completeSecondFactor(proof: SecondFactorProof) {
    return request(this.http.post<SecondFactorSignIn>('api/auth/login/second-factor', proof));
  }

  logout() {
    return request(this.http.post<null>('api/auth/logout', {}, { observe: 'body' }));
  }

  me(context?: HttpContext) {
    return request(this.http.get<CurrentUser>('api/me', context ? { context } : undefined));
  }

  changePassword(currentPassword: string, newPassword: string) {
    return request(this.http.put<null>('api/me/password', { currentPassword, newPassword }, { observe: 'body' }));
  }
}
