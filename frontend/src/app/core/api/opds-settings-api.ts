import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { request } from './http-request.js';

/** "Permitir OPDS" of "Configurações do servidor", for administrators. */
@Injectable({ providedIn: 'root' })
export class OpdsSettingsApi {
  private readonly http = inject(HttpClient);

  settings() {
    return request(this.http.get<{ allowed: boolean }>('api/settings/opds'));
  }

  save(allowed: boolean) {
    return request(this.http.put<{ allowed: boolean }>('api/settings/opds', { allowed }));
  }
}
