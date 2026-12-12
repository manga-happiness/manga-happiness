import { DestroyRef, Injectable, inject, signal } from '@angular/core';
import { errorMessage } from '../../../core/api/api-errors.js';
import { ReadingApiKeysApi } from '../../../core/api/reading-api-keys-api.js';
import { DEFAULT_OPDS_OPTIONS } from '../../../core/api/reading-api-keys.models.js';
import type {
  CreatedReadingApiKey,
  OpdsAutomationChoice,
  OpdsKeyOptions,
  ReadingApiKey,
  ReadingApiKeyScope,
} from '../../../core/api/reading-api-keys.models.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';

interface KeyDraft {
  scopes?: ReadingApiKeyScope[];
  opds?: OpdsKeyOptions;
}

/**
 * The signed-in user's reading API keys for the Preferences page: the list, creation with the secret
 * kept only in memory until the user dismisses it, the OPDS automations the user may choose, whether
 * the server serves OPDS, and revocation (which deletes the key) after a confirmation. Scopes and OPDS
 * options of each key are a draft until the page's "Salvar"; creating, revoking or reloading keeps
 * the draft of the keys that still exist. Older responses never replace newer ones.
 */
@Injectable()
export class ReadingApiKeys {
  private readonly api = inject(ReadingApiKeysApi);
  private readonly confirmation = inject(Confirmation);
  private readonly destroyRef = inject(DestroyRef);
  private readonly listState = signal<ReadingApiKey[]>([]);
  private readonly loadedState = signal(false);
  private readonly createdState = signal<CreatedReadingApiKey | null>(null);
  private readonly busyState = signal<'load' | 'create' | 'revoke' | null>(null);
  private readonly errorState = signal('');
  private readonly statusState = signal('');
  private readonly choicesState = signal<OpdsAutomationChoice[]>([]);
  private readonly opdsAllowedState = signal(true);
  private readonly draftsState = signal<ReadonlyMap<string, KeyDraft>>(new Map());
  private query = 0;

  readonly keys = this.listState.asReadonly();
  readonly loaded = this.loadedState.asReadonly();
  /** The key just created with its secret; shown once and forgotten when dismissed. */
  readonly created = this.createdState.asReadonly();
  readonly busy = this.busyState.asReadonly();
  readonly error = this.errorState.asReadonly();
  readonly status = this.statusState.asReadonly();
  /** The OPDS automations the user's role and tracker connections offer; empty hides the choice. */
  readonly choices = this.choicesState.asReadonly();
  /** Whether the server serves the OPDS catalog. */
  readonly opdsAllowed = this.opdsAllowedState.asReadonly();

  async load() {
    await this.run('load', null, async () => {
      const [keys, choices, status] = await Promise.all([this.api.list(), this.api.opdsChoices(), this.api.opdsStatus()]);

      this.setList(keys);
      this.choicesState.set(choices.automations);
      this.opdsAllowedState.set(status.opdsAllowed);
      this.loadedState.set(true);
    });
  }

  /** Resolves whether the key was created. */
  async create(name: string, scopes: ReadingApiKeyScope[]): Promise<boolean> {
    const trimmed = name.trim();

    if (!trimmed) {
      return false;
    }

    let created = false;

    await this.run('create', null, async () => {
      const issued = await this.api.create(trimmed, scopes);

      this.createdState.set(issued);
      this.setList(await this.api.list());
      created = true;
    });

    return created;
  }

  /** Forgets the secret of the key just created; it cannot be shown again. */
  dismissSecret() {
    this.createdState.set(null);
  }

  /** The key as the page shows it: its draft scopes and OPDS options over what the server keeps. */
  shown(key: ReadingApiKey): ReadingApiKey {
    const draft = this.draftsState().get(key.id);

    return { ...key, scopes: draft?.scopes ?? key.scopes, opds: draft?.opds ?? key.opds ?? DEFAULT_OPDS_OPTIONS };
  }

  editScope(key: ReadingApiKey, scope: ReadingApiKeyScope, enabled: boolean) {
    const scopes = this.shown(key).scopes.filter((item) => item !== scope);

    this.edit(key, { scopes: enabled ? [...scopes, scope].sort() : scopes });
  }

  editOpds(key: ReadingApiKey, options: OpdsKeyOptions) {
    this.edit(key, { opds: options });
  }

  /** The page draft: the scopes of every key, and the OPDS options edited on a key that keeps OPDS. */
  draft(): { keys: { id: string; scopes: ReadingApiKeyScope[]; opds?: OpdsKeyOptions }[] } {
    return {
      keys: this.listState().map((key) => {
        const shown = this.shown(key);
        const opds = this.draftsState().get(key.id)?.opds;

        return { id: key.id, scopes: shown.scopes, ...(opds && shown.scopes.includes('opds') ? { opds } : {}) };
      }),
    };
  }

  /** The keys the page's "Salvar" confirmed; the draft starts again from them. */
  applySaved(keys: ReadingApiKey[]) {
    this.listState.set(keys);
    this.draftsState.set(new Map());
    this.createdState.update((issued) => {
      const updated = issued && keys.find((key) => key.id === issued.key.id);

      return issued && updated ? { ...issued, key: updated } : issued;
    });
  }

  private edit(key: ReadingApiKey, patch: KeyDraft) {
    this.draftsState.update((drafts) => new Map(drafts).set(key.id, { ...drafts.get(key.id), ...patch }));
  }

  async revoke(key: ReadingApiKey) {
    const accepted = await this.confirmation.ask(
      {
        header: 'apiKeys.revoke.title',
        message: 'apiKeys.revoke.message',
        params: { name: key.name },
        accept: 'apiKeys.revoke.confirm',
        reject: 'apiKeys.revoke.cancel',
        destructive: true,
      },
      this.destroyRef,
    );

    if (!accepted) {
      return;
    }

    await this.run('revoke', 'apiKeys.revoked', async () => {
      await this.api.revoke(key.id);

      if (this.createdState()?.key.id === key.id) {
        this.createdState.set(null);
      }

      this.setList(await this.api.list());
    });
  }

  private setList(keys: ReadingApiKey[]) {
    const ids = new Set(keys.map((key) => key.id));

    this.listState.set(keys);
    this.draftsState.update((drafts) => new Map([...drafts].filter(([id]) => ids.has(id))));
  }

  private async run(kind: 'load' | 'create' | 'revoke', success: string | null, action: () => Promise<void>) {
    const query = ++this.query;

    this.busyState.set(kind);
    this.errorState.set('');
    this.statusState.set('');

    try {
      await action();

      if (query === this.query && success) {
        this.statusState.set(success);
      }
    } catch (error) {
      if (query === this.query) {
        this.errorState.set(errorMessage(error));
      }
    } finally {
      if (query === this.query) {
        this.busyState.set(null);
      }
    }
  }
}
