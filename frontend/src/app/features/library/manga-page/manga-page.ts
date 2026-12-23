import { LucideArrowLeft, LucideEllipsis } from '@lucide/angular';
import { Component, DestroyRef, computed, effect, inject, signal, untracked } from '@angular/core';
import { takeUntilDestroyed, toSignal } from '@angular/core/rxjs-interop';
import { map } from 'rxjs';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { TranslatePipe, translate } from '@ngx-translate/core';
import type { MenuItem } from '@openng/optimus-ui/api';
import { TieredMenu } from '@openng/optimus-ui/tieredmenu';
import { errorMessage } from '../../../core/api/api-errors.js';
import type { Details, WorkNsfw as WorkNsfwClassification } from '../../../core/api/catalog.models.js';
import { LibraryApi } from '../../../core/api/library-api.js';
import { PersonalLibraryApi } from '../../../core/api/personal-library-api.js';
import type { PersonalLibraryMembership } from '../../../core/api/personal-library.models.js';
import { AuthSession } from '../../../core/auth/auth-session.js';
import { LibraryEntries } from '../../../core/library/library-entries.js';
import { MANGA_ORIGIN_PARAM, fromServerLibrary, mangaOriginParams, originLibraryRoute } from '../../../core/library/manga-route.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { ChapterDownloads } from '../../catalog/manga-details/chapter-downloads.js';
import { MangaDetails } from '../../catalog/manga-details/manga-details.js';
import {
  RESTORE_SEARCH_STATE,
  SEARCH_CONTEXT_STATE,
  SearchContext,
  navigationToken,
  searchQueryParams,
} from '../../catalog/search-context.js';
import { CoverUpload } from '../cover-upload/cover-upload.js';
import { MangaEntry } from '../data-access/manga-entry.js';
import { LibraryMigration } from '../library-migration/library-migration.js';
import { WorkCategories } from '../work-categories/work-categories.js';
import { WorkCheckSchedule } from '../work-check-schedule/work-check-schedule.js';
import { WorkEditor } from '../work-editor/work-editor.js';
import { WorkNsfw } from '../work-nsfw/work-nsfw.js';

/**
 * Dedicated library entry page. Route parameters are followed while the component is reused;
 * a new identity never keeps the previous selection, messages, migration panel or actions.
 */
@Component({
  selector: 'app-manga-page',
  imports: [
    LucideArrowLeft,
    LucideEllipsis,
    TranslatePipe,
    RouterLink,
    TieredMenu,
    MangaDetails,
    LibraryMigration,
    WorkCategories,
    WorkCheckSchedule,
    WorkEditor,
    WorkNsfw,
    CoverUpload,
  ],
  providers: [MangaEntry, ChapterDownloads],
  templateUrl: './manga-page.html',
  styleUrl: './manga-page.scss',
})
export class MangaPage {
  protected readonly entry = inject(MangaEntry);
  private readonly auth = inject(AuthSession);
  /** Readers see the stored work; editing, removal, refresh, migration and downloads are curation. */
  protected readonly curator = computed(() => this.auth.hasRole('curator'));
  protected readonly admin = computed(() => this.auth.hasRole('admin'));
  protected readonly downloads = inject(ChapterDownloads);
  private readonly router = inject(Router);
  private readonly context = inject(SearchContext);
  private readonly library = inject(LibraryEntries);
  private readonly serverApi = inject(LibraryApi);
  private readonly confirmation = inject(Confirmation);
  private readonly destroyRef = inject(DestroyRef);
  private readonly personalApi = inject(PersonalLibraryApi);
  private readonly personalState = signal<PersonalLibraryMembership | null>(null);
  protected readonly personalMembership = this.personalState.asReadonly();
  private readonly personalBusyState = signal(false);
  protected readonly personalBusy = this.personalBusyState.asReadonly();
  private readonly personalErrorState = signal('');
  protected readonly personalError = this.personalErrorState.asReadonly();
  private readonly personalReload = signal(0);
  private readonly removingState = signal(false);
  protected readonly removing = this.removingState.asReadonly();
  private readonly removalErrorState = signal('');
  protected readonly removalError = this.removalErrorState.asReadonly();
  private readonly libraryId = computed(() => this.entry.data()?.manga.libraryId);
  private visit = 0;
  protected readonly migrationOpen = signal(false);
  protected readonly editorOpen = signal(false);
  protected readonly coverUploadOpen = signal(false);
  protected readonly fromSearch = signal(false);
  private searchToken: string | undefined;

  private readonly route = inject(ActivatedRoute);
  /** Whether the work was opened from "Biblioteca do servidor" (`?from=server-library`); otherwise "Minha biblioteca". */
  protected readonly fromServer = toSignal(
    this.route.queryParamMap.pipe(map((params) => fromServerLibrary(params.get(MANGA_ORIGIN_PARAM)))),
    {
      initialValue: fromServerLibrary(this.route.snapshot.queryParamMap.get(MANGA_ORIGIN_PARAM)),
    },
  );
  protected readonly originParams = computed(() => mangaOriginParams(this.fromServer()));
  protected readonly libraryRoute = computed(() => originLibraryRoute(this.fromServer()));
  protected readonly libraryBackLabel = computed(() => (this.fromServer() ? 'library.backServer' : 'library.back'));
  private readonly editLabel = translate('workEditor.title');
  private readonly migrateLabel = translate('migration.title');
  private readonly removeServerLabel = translate('library.remove');
  protected readonly workActions = computed<MenuItem[]>(() => {
    const actions: MenuItem[] = [];

    if (this.curator()) {
      actions.push(
        { label: this.editLabel(), disabled: this.entry.busy(), command: () => this.editorOpen.set(true) },
        { label: this.migrateLabel(), disabled: this.entry.busy(), command: () => this.migrationOpen.set(true) },
        {
          label: this.removeServerLabel(),
          disabled: this.entry.busy() || this.downloads.submitting() || this.removing() || this.personalBusy(),
          command: () => this.confirmServerRemoval(),
        },
      );
    }

    return actions;
  });

  constructor() {
    this.route.paramMap.pipe(takeUntilDestroyed()).subscribe((params) => {
      const state = this.router.currentNavigation()?.extras.state;

      this.searchToken = navigationToken(state, SEARCH_CONTEXT_STATE);
      this.fromSearch.set(this.context.isAvailable(this.searchToken));
      const started = this.entry.open({
        source: params.get('sourceId') ?? '',
        id: params.get('mangaId') ?? '',
        state: this.searchToken ? { [SEARCH_CONTEXT_STATE]: this.searchToken } : undefined,
      });

      if (started) {
        this.visit++;
        this.personalBusyState.set(false);
        this.removingState.set(false);
        this.removalErrorState.set('');
        this.migrationOpen.set(false);
        this.editorOpen.set(false);
        this.coverUploadOpen.set(false);
        this.downloads.reset();
      }
    });
    effect(() => {
      const current = this.entry.data()?.manga;
      const saved = this.library.entries().find((entry) => entry.libraryId === current?.libraryId);

      if (saved && current && saved.bindingRevision !== current.bindingRevision) {
        untracked(() => void this.entry.load());
      }
    });
    effect((onCleanup) => {
      const id = this.libraryId();

      this.personalReload();
      this.personalState.set(null);
      this.personalErrorState.set('');

      if (id) {
        const controller = new AbortController();
        const current = () => !controller.signal.aborted && this.libraryId() === id;

        onCleanup(() => controller.abort());
        void this.personalApi.membership(id, controller.signal).then(
          (membership) => {
            if (current()) {
              this.personalState.set(membership);
            }
          },
          (error: unknown) => {
            if (current()) {
              this.personalErrorState.set(errorMessage(error));
            }
          },
        );
      }
    });
  }

  /** The saved categories replace the work's list in the shared library view. */
  protected categoriesSaved(categories: string[]) {
    const details = this.entry.data();

    if (details) {
      this.entry.replace({ ...details, manga: { ...details.manga, categories } });
    }
  }

  protected nsfwSaved(nsfwClassification: WorkNsfwClassification, nsfw: boolean) {
    const details = this.entry.data();

    if (details) {
      this.entry.replace({ ...details, manga: { ...details.manga, nsfwClassification, nsfw } });
    }
  }

  protected personalCategoriesSaved(ids: string[]) {
    this.personalState.update((membership) => (membership ? { ...membership, categoryIds: ids } : null));
  }

  protected retryPersonal() {
    if (this.personalMembership()) {
      void this.togglePersonal();
    } else {
      this.personalReload.update((value) => value + 1);
    }
  }

  protected async togglePersonal() {
    const id = this.libraryId();
    const membership = this.personalMembership();

    if (!id || !membership || this.personalBusy()) {
      return;
    }

    const current = this.currentWork(id);

    this.personalErrorState.set('');
    this.personalBusyState.set(true);

    try {
      if (membership.included) {
        await this.personalApi.remove(id);
      } else {
        await this.personalApi.add([id]);
      }

      if (current()) {
        this.personalState.set({ included: !membership.included, categoryIds: [] });
      }
    } catch (error) {
      if (current()) {
        this.personalErrorState.set(errorMessage(error));
      }
    } finally {
      if (current()) {
        this.personalBusyState.set(false);
      }
    }
  }

  protected async confirmServerRemoval() {
    const id = this.libraryId();

    if (!id || !this.curator() || this.removing()) {
      return;
    }

    const current = this.currentWork(id);

    this.removingState.set(true);
    this.removalErrorState.set('');

    try {
      const { count } = await this.serverApi.affectedAccounts(id);

      if (!current()) {
        return;
      }

      const accepted = await this.confirmation.ask(
        {
          header: 'library.remove',
          message: count === 1 ? 'library.removeOneAccount' : 'library.removeManyAccounts',
          params: { count },
          accept: 'library.remove',
          reject: 'library.bulk.cancel',
          destructive: true,
        },
        this.destroyRef,
      );

      if (accepted && current()) {
        await this.entry.remove();
      }
    } catch (error) {
      if (current()) {
        this.removalErrorState.set(errorMessage(error));
      }
    } finally {
      if (current()) {
        this.removingState.set(false);
      }
    }
  }

  private currentWork(id: string) {
    const visit = this.visit;

    return () => !this.destroyRef.destroyed && this.visit === visit && this.libraryId() === id;
  }

  /** The saved names and description replace the shown ones; the lists of other screens read them again. */
  protected edited(details: Details) {
    this.editorOpen.set(false);
    this.entry.replace(details);
    void this.library.reload().catch(() => undefined);
  }

  protected coverUploaded(coverUrl: string) {
    this.coverUploadOpen.set(false);
    this.entry.coverChosen(coverUrl);
  }

  protected migrated(details: Details) {
    this.migrationOpen.set(false);
    this.entry.replace(details);
  }

  /** Contextual return: restores the originating search only while its context is available. */
  protected back() {
    const token = this.searchToken;
    const snapshot = this.context.peek(token);

    if (snapshot) {
      void this.router.navigate(['/sources/search'], {
        queryParams: searchQueryParams(snapshot),
        state: { [RESTORE_SEARCH_STATE]: token },
      });
    } else {
      void this.router.navigateByUrl(this.libraryRoute());
    }
  }
}
