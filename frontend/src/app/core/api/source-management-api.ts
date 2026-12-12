import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type {
  RepositoryHeader,
  RepositoryTestResult,
  SourceInstallation,
  SourceOffer,
  SourceOperation,
  SourceRepository,
} from './source-management.models.js';
import { request, segment } from './http-request.js';

const repositories = 'api/source-repositories';

/** Peer repositories, offers, installations and coordinated lifecycle operations. */
@Injectable({ providedIn: 'root' })
export class SourceManagementApi {
  private readonly http = inject(HttpClient);

  repositories() {
    return request(this.http.get<SourceRepository[]>(repositories));
  }

  testRepository(url: string, headers: RepositoryHeader[]) {
    return request(this.http.post<RepositoryTestResult>(`${repositories}/test`, { url, headers }));
  }

  registerRepository(url: string, headers?: RepositoryHeader[]) {
    return request(this.http.post<SourceRepository>(repositories, { url, ...(headers ? { headers } : {}) }));
  }

  repositoryHeaders(id: string) {
    return request(this.http.get<{ headers: RepositoryHeader[] }>(`${repositories}/${segment(id)}/authentication`));
  }

  updateRepository(id: string, url: string, headers: RepositoryHeader[], expectedRevision: number) {
    return request(
      this.http.put<SourceRepository>(`${repositories}/${segment(id)}`, {
        url,
        headers,
        expectedRevision,
      }),
    );
  }

  setRepositoryAuthentication(id: string, headers: RepositoryHeader[] | null) {
    return request(
      this.http.post<SourceRepository>(`${repositories}/${segment(id)}/authentication`, {
        headers,
      }),
    );
  }

  /** Reads every repository index again; a failing index keeps its last valid catalog and reports its error code. */
  refreshRepositories() {
    return request(this.http.post<SourceRepository[]>(`${repositories}/refresh`, {}));
  }

  refreshRepository(id: string) {
    return request(this.http.post<SourceRepository>(`${repositories}/${segment(id)}/refresh`, {}));
  }

  removeRepository(id: string) {
    return request(this.http.delete<void>(`${repositories}/${segment(id)}`));
  }

  /** Same-origin link to the stored index JSON; credentials stay server side. */
  repositoryIndexUrl(id: string) {
    return `${repositories}/${segment(id)}/index`;
  }

  catalog() {
    return request(this.http.get<SourceOffer[]>('api/source-catalog'));
  }

  installations() {
    return request(this.http.get<SourceInstallation[]>('api/source-installations'));
  }

  operations() {
    return request(this.http.get<SourceOperation[]>('api/source-operations'));
  }

  install(offer: SourceOffer) {
    return request(
      this.http.post<SourceOperation>('api/source-installations', {
        offerId: offer.id,
        catalogRevision: offer.catalogRevision,
        operationId: crypto.randomUUID(),
      }),
    );
  }

  update(installed: SourceInstallation, offer: SourceOffer) {
    return request(
      this.http.post<SourceOperation>(`api/source-installations/${segment(installed.sourceId)}/update`, {
        expectedRevision: installed.revision,
        offerId: offer.id,
        catalogRevision: offer.catalogRevision,
        operationId: crypto.randomUUID(),
      }),
    );
  }

  /** Forced reinstall: replaces the installation with the registered origin's offer even if its version is equal or older. */
  reinstall(installed: SourceInstallation, offer: SourceOffer) {
    return request(
      this.http.post<SourceOperation>(`api/source-installations/${segment(installed.sourceId)}/reinstall`, {
        expectedRevision: installed.revision,
        offerId: offer.id,
        catalogRevision: offer.catalogRevision,
        operationId: crypto.randomUUID(),
      }),
    );
  }

  uninstall(installed: SourceInstallation) {
    return request(
      this.http.post<SourceOperation>(`api/source-installations/${segment(installed.sourceId)}/uninstall`, {
        expectedRevision: installed.revision,
        operationId: crypto.randomUUID(),
      }),
    );
  }

  cancelOperation(operation: SourceOperation) {
    return request(
      this.http.post<SourceOperation>(`api/source-operations/${segment(operation.id)}/cancel`, {
        expectedRevision: operation.revision,
      }),
    );
  }
}
