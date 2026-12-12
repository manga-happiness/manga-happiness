import { SettingsSection } from '../../../shared/ui/settings-section/settings-section.js';
import { SaveBar } from '../../../shared/ui/save-bar/save-bar.js';
import { CdkDrag, CdkDragHandle, CdkDropList, moveItemInArray, type CdkDragDrop } from '@angular/cdk/drag-drop';
import { Component, DestroyRef, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { errorMessage } from '../../../core/api/api-errors.js';
import { ProxiesApi } from '../../../core/api/proxies-api.js';
import type { ProxyCategory, ProxyEndpointDraft, ProxyEntryEdit, ProxyList } from '../../../core/api/proxy.models.js';
import { emptyProxyCredential, proxyCategories } from '../../../core/api/proxy.models.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { ProxyFields } from '../proxy-fields/proxy-fields.js';

interface ProxyDraft {
  key: string;
  edit: ProxyEntryEdit;
  hasCredential: boolean;
  credentialMissing: boolean;
  unused: boolean;
}

@Component({
  selector: 'app-proxy-settings',
  imports: [SettingsSection, SaveBar, CdkDrag, CdkDragHandle, CdkDropList, FormsModule, TranslatePipe, ButtonModule, ProxyFields],
  templateUrl: './proxy-settings.html',
  styleUrl: './proxy-settings.scss',
})
export class ProxySettings {
  private readonly api = inject(ProxiesApi);
  private readonly confirmation = inject(Confirmation);
  private readonly owner = inject(DestroyRef);
  private readonly revision = signal<string | null>(null);
  private nextDraft = 0;
  protected readonly categories = proxyCategories;
  protected readonly drafts = signal<ProxyDraft[]>([]);
  protected readonly busy = signal(false);
  protected readonly loaded = signal(false);
  protected readonly saved = signal(false);
  protected readonly error = signal('');

  constructor() {
    void this.load();
  }

  protected async load() {
    try {
      this.accept(await this.api.list());
    } catch (error) {
      this.error.set(errorMessage(error));
    }
  }

  protected add() {
    this.saved.set(false);
    this.drafts.update((drafts) => [
      ...drafts,
      {
        key: `new-${++this.nextDraft}`,
        hasCredential: false,
        credentialMissing: false,
        unused: false,
        edit: { name: '', enabled: true, address: '', allCategories: true, categories: [], credential: emptyProxyCredential() },
      },
    ]);
  }

  protected update(key: string, patch: Partial<ProxyEntryEdit>) {
    this.saved.set(false);
    this.drafts.update((drafts) => drafts.map((draft) => (draft.key === key ? { ...draft, edit: { ...draft.edit, ...patch } } : draft)));
  }

  protected endpoint(key: string, draft: ProxyEndpointDraft) {
    this.update(key, draft);
  }

  protected selectCategory(draft: ProxyDraft, category: ProxyCategory, checked: boolean) {
    const selected = draft.edit.categories.filter((value) => value !== category);

    this.update(draft.key, { categories: checked ? [...selected, category] : selected });
  }

  protected drop(event: CdkDragDrop<ProxyDraft[]>) {
    this.move(event.previousIndex, event.currentIndex);
  }

  protected move(from: number, to: number) {
    if (to < 0 || to >= this.drafts().length || from === to || this.busy()) return;
    const drafts = [...this.drafts()];

    moveItemInArray(drafts, from, to);
    this.drafts.set(drafts);
    this.saved.set(false);
  }

  protected async remove(draft: ProxyDraft) {
    const accepted = await this.confirmation.ask(
      {
        header: 'proxies.remove',
        message: 'proxies.confirmRemove',
        params: { name: draft.edit.name },
        accept: 'proxies.remove',
        reject: 'proxies.cancel',
        destructive: true,
      },
      this.owner,
    );

    if (accepted && !this.busy()) {
      this.drafts.update((drafts) => drafts.filter((row) => row.key !== draft.key));
      this.saved.set(false);
    }
  }

  protected async save() {
    const revision = this.revision();

    if (revision === null || this.busy()) return;
    this.busy.set(true);
    this.error.set('');
    this.saved.set(false);

    try {
      this.accept(
        await this.api.save(
          revision,
          this.drafts().map(({ edit }) => ({ ...edit, address: edit.address.trim() })),
        ),
      );
      this.saved.set(true);
    } catch (error) {
      this.error.set(errorMessage(error));
    } finally {
      this.busy.set(false);
    }
  }

  private accept(result: ProxyList) {
    this.revision.set(result.listRevision);
    this.drafts.set(
      result.proxies.map(({ hasCredential, credentialMissing, unused, ...entry }) => ({
        key: entry.id,
        hasCredential,
        credentialMissing,
        unused,
        edit: { ...entry, credential: emptyProxyCredential() },
      })),
    );
    this.loaded.set(true);
    this.error.set('');
  }
}
