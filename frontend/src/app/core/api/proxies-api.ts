import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { request } from './http-request.js';
import type { ProxyEndpointDraft, ProxyEntryEdit, ProxyList, ProxyTestResult, SourceProxy, SourceProxyMode } from './proxy.models.js';
import { testProxyEndpoint } from './proxy.models.js';

@Injectable({ providedIn: 'root' })
export class ProxiesApi {
  private readonly http = inject(HttpClient);
  private readonly path = 'api/settings/proxies';

  list() {
    return request(this.http.get<ProxyList>(this.path));
  }

  save(listRevision: string, proxies: ProxyEntryEdit[]) {
    return request(this.http.put<ProxyList>(this.path, { listRevision, proxies }));
  }

  source(sourceId: string) {
    return request(this.http.get<SourceProxy>(this.sourcePath(sourceId)));
  }

  saveSource(sourceId: string, revision: string | null, mode: SourceProxyMode, draft: ProxyEndpointDraft) {
    const path = this.sourcePath(sourceId);

    if (mode === 'INHERIT') {
      const query = revision === null ? '' : `?revision=${encodeURIComponent(revision)}`;

      return request(this.http.delete<SourceProxy>(path + query));
    }

    return request(this.http.put<SourceProxy>(path, { revision, mode, ...(mode === 'OVERRIDE' ? draft : {}) }));
  }

  test(draft: ProxyEndpointDraft, sourceId?: string, existingId?: string) {
    const endpoint = testProxyEndpoint(draft);

    if (!endpoint) throw new Error('INVALID_PROXY_ADDRESS');
    const path = sourceId ? this.sourcePath(sourceId) : this.path;

    return request(this.http.post<ProxyTestResult>(path + '/test', { ...endpoint, ...(existingId ? { existingId } : {}) }));
  }

  private sourcePath(sourceId: string) {
    return `api/sources/${encodeURIComponent(sourceId)}/proxy`;
  }
}
