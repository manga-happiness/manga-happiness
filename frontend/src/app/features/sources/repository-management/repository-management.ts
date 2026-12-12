import { LucideExternalLink, LucideTrash2, LucideTriangleAlert } from '@lucide/angular';
import { Component, DestroyRef, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { SourceManagementApi } from '../../../core/api/source-management-api.js';
import { errorCodeMessage, errorMessage } from '../../../core/api/api-errors.js';
import type { RepositoryHeader, RepositoryTestResult, SourceRepository } from '../../../core/api/source-management.models.js';
import { SourceAvailability } from '../../../core/source-availability/source-availability.js';
import { UiDate } from '../../../shared/presentation/ui-date.js';
import { UiNumber } from '../../../shared/presentation/ui-number.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { RepositoryHeadersEditor } from '../repository-headers-editor/repository-headers-editor.js';

/**
 * Peer repositories: explicit registration (optionally tested first), editing of URL/headers by
 * revision, refresh and removal. Headers are loaded only for the open editor and are not cached.
 */
@Component({
  selector: 'app-repository-management',
  imports: [LucideExternalLink, LucideTrash2, LucideTriangleAlert, RepositoryHeadersEditor, FormsModule, TranslatePipe, UiDate, UiNumber],
  templateUrl: './repository-management.html',
  styleUrl: './repository-management.scss',
})
export class RepositoryManagement {
  private readonly api = inject(SourceManagementApi);
  protected readonly availability = inject(SourceAvailability);
  protected readonly repositories = this.availability.repositories;
  protected readonly url = signal('');
  protected readonly headers = signal<RepositoryHeader[]>([]);
  protected readonly error = signal('');
  protected readonly testing = signal(false);
  protected readonly testResult = signal<RepositoryTestResult | null>(null);
  protected readonly busy = signal(false);
  protected readonly editingId = signal('');
  protected readonly editUrl = signal('');
  protected readonly loadingEditor = signal(false);
  protected readonly editorReady = signal(false);
  protected readonly editingError = signal('');
  private readonly confirmation = inject(Confirmation);
  private readonly destroyRef = inject(DestroyRef);
  private readonly repositoryHeaders = signal<Record<string, RepositoryHeader[]>>({});
  private editRevision = 0;

  constructor() {
    void this.availability.reloadSourceManagement().catch((error: unknown) => {
      this.error.set(errorMessage(error));
    });
  }

  protected code(code: string | null) {
    return errorCodeMessage(code);
  }

  protected indexLink(id: string) {
    return this.api.repositoryIndexUrl(id);
  }

  protected draftHeaders(id: string): RepositoryHeader[] {
    return this.repositoryHeaders()[id] ?? [];
  }

  protected setHeaders(id: string, headers: RepositoryHeader[]) {
    this.repositoryHeaders.update((all) => ({ ...all, [id]: headers }));
  }

  private async command(action: () => Promise<unknown>) {
    if (this.busy()) {
      return;
    }

    this.busy.set(true);
    this.error.set('');

    try {
      await action();
      await this.availability.reloadRepositories();
    } catch (error) {
      this.error.set(errorMessage(error));
    } finally {
      this.busy.set(false);
    }
  }

  /** Validates the draft index without registering it or storing credentials. */
  protected async testRepository() {
    if (this.busy()) {
      return;
    }

    this.testResult.set(null);
    this.error.set('');
    const url = this.url().trim();

    if (!url) {
      this.error.set('sourceManager.urlRequired');

      return;
    }

    const headers = this.prepareHeaders(this.headers());

    if (!headers) {
      return;
    }

    this.busy.set(true);
    this.testing.set(true);

    try {
      this.testResult.set(await this.api.testRepository(url, headers));
    } catch (error) {
      this.error.set(errorMessage(error));
    } finally {
      this.testing.set(false);
      this.busy.set(false);
    }
  }

  protected async register() {
    this.testResult.set(null);

    if (!this.url().trim()) {
      this.error.set('sourceManager.urlRequired');

      return;
    }

    const headers = this.prepareHeaders(this.headers());

    if (!headers) {
      return;
    }

    this.headers.set([]);
    await this.command(async () => {
      const repository = await this.api.registerRepository(this.url().trim(), headers.length ? headers : undefined);

      this.url.set('');
      await this.api.refreshRepository(repository.id);
    });
  }

  private prepareHeaders(drafts: RepositoryHeader[]): RepositoryHeader[] | null {
    const headers = drafts
      .filter((header) => header.name.trim() || header.value)
      .map((header) => ({ name: header.name.trim(), value: header.value }));

    if (headers.some((header) => !header.name)) {
      this.error.set('sourceManager.invalidHeaders');

      return null;
    }

    return headers;
  }

  protected async openEditor(repository: SourceRepository) {
    if (this.busy()) {
      return;
    }

    this.closeEditor();
    this.editingId.set(repository.id);
    this.editUrl.set(repository.url);
    this.editRevision = repository.revision;
    this.loadingEditor.set(true);
    this.busy.set(true);

    try {
      const response = await this.api.repositoryHeaders(repository.id);

      if (this.editingId() !== repository.id) {
        return;
      }

      this.setHeaders(repository.id, response.headers);
      this.editorReady.set(true);
    } catch (error) {
      if (this.editingId() === repository.id) {
        this.editingError.set(errorMessage(error));
      }
    } finally {
      this.loadingEditor.set(false);
      this.busy.set(false);
    }
  }

  protected closeEditor() {
    this.repositoryHeaders.set({});
    this.editingId.set('');
    this.editorReady.set(false);
    this.editingError.set('');
  }

  protected async saveHeaders(repository: SourceRepository) {
    if (this.busy() || !this.editorReady()) {
      return;
    }

    const headers = this.prepareHeaders(this.draftHeaders(repository.id));

    if (!headers) {
      this.editingError.set(this.error());
      this.error.set('');

      return;
    }

    const url = this.editUrl().trim();

    if (!url) {
      this.editingError.set('sourceManager.urlRequired');

      return;
    }

    this.busy.set(true);
    this.editingError.set('');

    try {
      await this.api.updateRepository(repository.id, url, headers, this.editRevision);
      const refreshed = await this.api.refreshRepository(repository.id);

      this.editUrl.set(refreshed.url);
      this.editRevision = refreshed.revision;
      await this.availability.reloadSourceManagement();
    } catch (error) {
      this.editingError.set(errorMessage(error));
    } finally {
      this.busy.set(false);
    }
  }

  protected async removeHeaders(repository: SourceRepository) {
    if (this.busy()) {
      return;
    }

    this.busy.set(true);
    this.editingError.set('');

    try {
      await this.api.setRepositoryAuthentication(repository.id, null);
      const refreshed = await this.api.refreshRepository(repository.id);

      this.editRevision = refreshed.revision;
      this.setHeaders(repository.id, []);
      await this.availability.reloadSourceManagement();
    } catch (error) {
      this.editingError.set(errorMessage(error));
    } finally {
      this.busy.set(false);
    }
  }

  protected refresh(repository: SourceRepository) {
    return this.command(() => this.api.refreshRepository(repository.id));
  }

  protected async remove(repository: SourceRepository) {
    if (this.busy()) {
      return;
    }

    const accepted = await this.confirmation.ask(
      {
        header: 'sourceManager.removeRepository',
        message: 'sourceManager.removeRepositoryConsequence',
        accept: 'sourceManager.confirmRemoval',
        reject: 'sourceManager.keep',
        destructive: true,
      },
      this.destroyRef,
    );

    if (accepted) {
      await this.command(() => this.api.removeRepository(repository.id));
    }
  }
}
