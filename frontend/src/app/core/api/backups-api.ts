import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type { BackupOverview, BackupSettingsDraft, StoredBackup } from './backups.models.js';
import { request, segment } from './http-request.js';

/** Backups, administrators only; the password of the automatic backups is write-only. */
@Injectable({ providedIn: 'root' })
export class BackupsApi {
  private readonly http = inject(HttpClient);

  overview() {
    return request(this.http.get<BackupOverview>('api/backups'));
  }

  /** A manual backup: [password] (exactly as typed) is used for this file only and never stored. */
  create(groups: string[], password: string | null) {
    return request(this.http.post<StoredBackup>('api/backups', { groups, password }));
  }

  saveSettings(settings: BackupSettingsDraft) {
    return request(this.http.put<BackupOverview>('api/backups/settings', settings));
  }

  /** The password of the automatic backups, exactly as typed: never trimmed. */
  setPassword(password: string) {
    return request(this.http.put<null>('api/backups/password', { password }));
  }

  removePassword() {
    return request(this.http.delete<null>('api/backups/password'));
  }

  /** The address that downloads a backup as stored. */
  downloadUrl(id: string) {
    return `api/backups/files/${segment(id)}`;
  }

  remove(id: string) {
    return request(this.http.delete<null>(`api/backups/files/${segment(id)}`));
  }
}
