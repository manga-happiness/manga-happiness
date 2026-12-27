import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type { Role } from './auth.models.js';
import type { ManagedUser } from './users.models.js';
import { request, segment } from './http-request.js';

/** Administrator user management. */
@Injectable({ providedIn: 'root' })
export class UsersApi {
  private readonly http = inject(HttpClient);

  list() {
    return request(this.http.get<ManagedUser[]>('api/users'));
  }

  create(username: string, password: string, role: Role) {
    return request(this.http.post<ManagedUser>('api/users', { username, password, role }));
  }

  changeRole(id: string, role: Role) {
    return request(this.http.put<ManagedUser>(`api/users/${segment(id)}`, { role }));
  }

  setDisabled(id: string, disabled: boolean) {
    return request(this.http.put<ManagedUser>(`api/users/${segment(id)}`, { disabled }));
  }

  resetPassword(id: string, password: string) {
    return request(this.http.post<null>(`api/users/${segment(id)}/password`, { password }, { observe: 'body' }));
  }

  /** Turns off another account's second factor; its sessions end and its known devices are forgotten. */
  disableSecondFactor(id: string) {
    return request(this.http.delete<null>(`api/users/${segment(id)}/second-factor`, { observe: 'body' }));
  }

  remove(id: string) {
    return request(this.http.delete<null>(`api/users/${segment(id)}`, { observe: 'body' }));
  }
}
