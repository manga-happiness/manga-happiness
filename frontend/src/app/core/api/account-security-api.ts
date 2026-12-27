import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type { ActiveSession, RecoveryCodes, SecondFactorSetup, SecondFactorStatus } from './account-security.models.js';
import type { SecondFactorProof } from './auth.models.js';
import { request, segment } from './http-request.js';

/** The security sections of the signed-in user's own account: active sessions and the second factor. */
@Injectable({ providedIn: 'root' })
export class AccountSecurityApi {
  private readonly http = inject(HttpClient);

  sessions() {
    return request(this.http.get<ActiveSession[]>('api/me/sessions'));
  }

  /** Ends one session; ending the current one signs out. */
  endSession(id: string) {
    return request(this.http.delete<null>(`api/me/sessions/${segment(id)}`, { observe: 'body' }));
  }

  endOtherSessions() {
    return request(this.http.post<null>('api/me/sessions/end-others', {}, { observe: 'body' }));
  }

  secondFactor() {
    return request(this.http.get<SecondFactorStatus>('api/me/second-factor'));
  }

  startSetup(currentPassword: string) {
    return request(this.http.post<SecondFactorSetup>('api/me/second-factor/setup', { currentPassword }));
  }

  /** Activates the pending second factor; the account's other sessions end. */
  confirm(code: string) {
    return request(this.http.post<RecoveryCodes>('api/me/second-factor/confirm', { code }));
  }

  regenerateRecoveryCodes(currentPassword: string, code: string) {
    return request(this.http.post<RecoveryCodes>('api/me/second-factor/recovery-codes', { currentPassword, code }));
  }

  disable(currentPassword: string, proof: SecondFactorProof) {
    return request(this.http.post<null>('api/me/second-factor/disable', { currentPassword, ...proof }, { observe: 'body' }));
  }
}
