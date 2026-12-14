import { HttpClient, HttpHeaders } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type { MihonCatalogWork, MihonExportItem, MihonKind, MihonSession, MihonTargetChoice } from './mihon.models.js';
import { request, segment } from './http-request.js';

const base = (kind: MihonKind) => `api/mihon/${kind}`;

/**
 * Mihon backups: the personal import and export of every role, and the server catalog import of
 * curators and administrators. Each session belongs to the caller and its kind.
 */
@Injectable({ providedIn: 'root' })
export class MihonApi {
  private readonly http = inject(HttpClient);

  /** The caller's newest session of [kind], or null. */
  async current(kind: MihonKind, signal?: AbortSignal): Promise<MihonSession | null> {
    return (await request(this.http.get<MihonSession | null>(`${base(kind)}/current`), signal)) ?? null;
  }

  session(kind: MihonKind, id: string, signal?: AbortSignal) {
    return request(this.http.get<MihonSession>(`${base(kind)}/${segment(id)}`), signal);
  }

  /** Sends the backup file as the request body and starts the analysis. */
  start(kind: MihonKind, file: Blob) {
    const headers = new HttpHeaders({ 'Content-Type': 'application/octet-stream' });

    return request(this.http.post<MihonSession>(base(kind), file, { headers }));
  }

  choose(kind: MihonKind, id: string, key: number, target: MihonTargetChoice) {
    return request(this.http.post<MihonSession>(`${base(kind)}/${segment(id)}/works/${key}/target`, target));
  }

  skip(kind: MihonKind, id: string, key: number, skipped: boolean) {
    return request(this.http.post<MihonSession>(`${base(kind)}/${segment(id)}/works/${key}/skip`, { skipped }));
  }

  skipLink(id: string, key: number, provider: string, skipped: boolean) {
    return request(
      this.http.post<MihonSession>(`${base('personal')}/${segment(id)}/works/${key}/links/${segment(provider)}/skip`, { skipped }),
    );
  }

  resolve(kind: MihonKind, id: string) {
    return request(this.http.post<MihonSession>(`${base(kind)}/${segment(id)}/resolve`, {}));
  }

  confirm(kind: MihonKind, id: string) {
    return request(this.http.post<MihonSession>(`${base(kind)}/${segment(id)}/confirm`, {}));
  }

  discard(kind: MihonKind, id: string, analysisOnly = false) {
    const options = analysisOnly ? { params: { analysisOnly: 'true' } } : {};

    return request(this.http.post<void>(`${base(kind)}/${segment(id)}/discard`, {}, options));
  }

  catalog(query: string, source: string, signal?: AbortSignal) {
    const params = source ? { query, source } : { query };

    return request(this.http.get<MihonCatalogWork[]>(`${base('personal')}/catalog`, { params }), signal);
  }

  validateCredential(id: string, provider: string) {
    return request(this.http.post<MihonSession>(`${base('personal')}/${segment(id)}/credentials/${segment(provider)}/validate`, {}));
  }

  acceptCredential(id: string, provider: string) {
    return request(this.http.post<MihonSession>(`${base('personal')}/${segment(id)}/credentials/${segment(provider)}/accept`, {}));
  }

  applyPendingLinks(id: string) {
    return request(this.http.post<MihonSession>(`${base('personal')}/${segment(id)}/links/apply`, {}));
  }

  /** Installs, in a server session, an offer the session suggested; returns the source operation. */
  install(id: string, offerId: string) {
    return request(this.http.post<{ operationId: string }>(`${base('server')}/${segment(id)}/offers/${segment(offerId)}/install`, {}));
  }

  exportPreview(signal?: AbortSignal) {
    return request(this.http.get<MihonExportItem[]>('api/mihon/export'), signal);
  }

  /** The address of the caller's export file, downloaded by the browser with the session cookie. */
  readonly exportFile = 'api/mihon/export/file';
}
