import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type { RunnerReleases, RunnerRestart, RunnerSettings, RunnerSettingsDraft, RunnerStatus } from './runner.models.js';
import { request } from './http-request.js';

/** The "Runner" tab of the server settings, administrators only. */
@Injectable({ providedIn: 'root' })
export class RunnerApi {
  private readonly http = inject(HttpClient);

  settings() {
    return request(this.http.get<RunnerSettings>('api/settings/runner'));
  }

  saveSettings(value: RunnerSettingsDraft) {
    return request(this.http.put<RunnerSettings>('api/settings/runner', value));
  }

  status() {
    return request(this.http.get<RunnerStatus>('api/settings/runner/status'));
  }

  /** Operations a restart would interrupt now. */
  restartImpact() {
    return request(this.http.get<RunnerRestart>('api/settings/runner/restart'));
  }

  restart() {
    return request(this.http.post<RunnerRestart>('api/settings/runner/restart', {}));
  }

  check() {
    return request(this.http.post<RunnerReleases>('api/settings/runner/releases/check', {}));
  }

  install(version: string) {
    return request(this.http.post<RunnerReleases>('api/settings/runner/releases/install', { version }));
  }

  returnToPrevious() {
    return request(this.http.post<RunnerReleases>('api/settings/runner/releases/previous', {}));
  }

  returnToBundled() {
    return request(this.http.post<RunnerReleases>('api/settings/runner/releases/bundled', {}));
  }
}
