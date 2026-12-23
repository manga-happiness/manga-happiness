import { LucideArrowLeft, LucideExternalLink, LucideLoaderCircle, LucideRefreshCw, LucideSearch, LucideUnlink } from '@lucide/angular';
import { Component, ElementRef, computed, effect, inject, input, output, signal, untracked, viewChild } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { DialogModule } from '@openng/optimus-ui/dialog';
import { TabsModule } from '@openng/optimus-ui/tabs';
import type { TrackerEntry, TrackerListStatus, TrackerWork } from '../../../core/api/trackers.models.js';
import { TrackerLinksState } from '../data-access/tracker-links-state.js';

/** The editable fields of the list entry; the chapter count stays text while it is typed. */
interface EntryDraft {
  status: TrackerListStatus;
  chaptersRead: string;
  score: string;
  startDate: string;
  finishDate: string;
}

export const LIST_STATUSES: readonly TrackerListStatus[] = ['reading', 'completed', 'on_hold', 'dropped', 'planned', 'rereading'];
export const SCORES = Array.from({ length: 10 }, (_, index) => String(10 - index));

/**
 * The dialog that links the work to remote works, shared by search and library, with one tab per
 * tracker connection. A tab without a link searches, starting from the work title as an editable
 * term, and only choosing a result links it. A linked tab edits the work in the account's list
 * (status, chapters read, score and dates) and can change or remove the link. Cancelling changes
 * nothing; focus starts in the tab's first field and the owner returns it to its opener.
 */
@Component({
  selector: 'app-tracker-link-dialog',
  imports: [
    LucideArrowLeft,
    LucideExternalLink,
    LucideLoaderCircle,
    LucideRefreshCw,
    LucideSearch,
    LucideUnlink,
    FormsModule,
    RouterLink,
    TranslatePipe,
    ButtonModule,
    DialogModule,
    TabsModule,
  ],
  templateUrl: './tracker-link-dialog.html',
  styleUrl: './tracker-link-dialog.scss',
})
export class TrackerLinkDialog {
  protected readonly trackers = inject(TrackerLinksState);
  readonly open = input(false);
  /** The work title, the initial search term. */
  readonly workTitle = input('');
  /** The work's other names, offered as terms; one is searched only when the person chooses it. */
  readonly otherNames = input<readonly string[]>([]);
  readonly closed = output<void>();
  protected readonly statuses = LIST_STATUSES;
  protected readonly scores = SCORES;
  /** Rows of the loading skeletons: the five entry fields or the first search results. */
  protected readonly placeholders = [0, 1, 2, 3, 4];
  protected readonly query = signal('');
  protected readonly connectionId = signal('');
  protected readonly searched = signal(false);
  /** The linked tab is searching for another work to replace its link. */
  protected readonly replacing = signal(false);
  protected readonly draft = signal<EntryDraft | null>(null);
  /** Chapters filled in from local reading because the service has none; not saved until **Salvar**. */
  protected readonly suggested = signal<number | null>(null);
  /** From each opening until the connections and links are known and the first tab is chosen. */
  protected readonly choosing = signal(false);
  protected readonly current = computed(() => this.trackers.linkOf(this.connectionId()));
  protected readonly entry = computed(() => this.trackers.entries().get(this.connectionId()));
  protected readonly searching = computed(() => !this.current() || this.replacing());
  /** The list entry editor is shown: its **Salvar** stays in the footer, next to **Fechar**, outside the scroll. */
  protected readonly entryForm = computed(() => !this.choosing() && !this.searching() && !!this.draft());
  protected readonly draftInvalid = computed(() => {
    const draft = this.draft();
    const total = this.entry()?.entry?.totalChapters ?? this.current()?.chapters ?? null;
    const chapters = Number(draft?.chaptersRead);

    return (
      !draft ||
      !Number.isInteger(chapters) ||
      chapters < 0 ||
      (total !== null && chapters > total) ||
      (!!draft.startDate && !!draft.finishDate && draft.finishDate < draft.startDate)
    );
  });
  private readonly term = viewChild<ElementRef<HTMLInputElement>>('term');

  constructor() {
    // A loaded entry fills the form; a work not in the list starts as being read from chapter 0.
    // When the service has no chapter read yet but local reading has, that count is offered unsaved.
    effect(() => {
      const state = this.entry();

      if (state && !state.loading && !state.error) {
        untracked(() => {
          const draft = draftOf(state.entry);
          const total = state.entry?.totalChapters ?? null;
          const local = Math.min(state.localChapters ?? 0, total ?? Infinity);
          const offer = !state.saved && (state.entry?.chaptersRead ?? 0) === 0 && local > 0;

          this.suggested.set(offer ? local : null);
          this.draft.set(offer ? { ...draft, chaptersRead: String(local) } : draft);
        });
      }
    });
    // Every opening shows a skeleton until it knows which tab to start on.
    effect(() => {
      if (this.open()) {
        untracked(() => this.choosing.set(true));
      }
    });
    // Every opening starts on the first tab with a link, else on the first tab, from the work title.
    effect(() => {
      if (this.choosing() && this.trackers.ready()) {
        untracked(() => {
          const connections = this.trackers.connections();
          const linked = connections.find((connection) => this.trackers.linkOf(connection.id));

          this.choosing.set(false);
          this.select((linked ?? connections[0])?.id ?? '');
        });
      }
    });
  }

  /** The tab may have been chosen before the dialog finished opening: its term gets the focus now. */
  protected shown() {
    if (!this.choosing() && !this.current()) {
      this.focusTerm();
    }
  }

  protected select(id: string | number | undefined) {
    const connectionId = typeof id === 'string' ? id : '';

    this.connectionId.set(connectionId);
    this.replacing.set(false);
    this.trackers.resetSearch();
    this.searched.set(false);
    this.query.set(this.workTitle());
    this.draft.set(null);
    this.suggested.set(null);

    if (this.trackers.linkOf(connectionId)) {
      void this.trackers.loadEntry(connectionId);
    } else {
      this.focusTerm();
    }
  }

  protected replace() {
    this.replacing.set(true);
    this.trackers.resetSearch();
    this.searched.set(false);
    this.query.set(this.workTitle());
    this.focusTerm();
  }

  protected keepLink() {
    this.replacing.set(false);
    this.trackers.resetSearch();
  }

  protected async search() {
    if (!this.connectionId() || !this.query().trim()) {
      return;
    }

    this.searched.set(true);
    await this.trackers.search(this.connectionId(), this.query());
  }

  protected searchTerm(term: string) {
    this.query.set(term);
    void this.search();
  }

  /** Linking the chosen result shows its entry in the same tab. */
  protected async choose(result: TrackerWork) {
    if (await this.trackers.link(this.connectionId(), result)) {
      this.replacing.set(false);
      this.trackers.resetSearch();
      this.draft.set(null);
      void this.trackers.loadEntry(this.connectionId());
    }
  }

  protected async unlink() {
    if (await this.trackers.unlink(this.connectionId())) {
      this.select(this.connectionId());
    }
  }

  protected edit(patch: Partial<EntryDraft>) {
    const draft = this.draft();

    if (draft) {
      this.draft.set({ ...draft, ...patch });

      if (patch.chaptersRead !== undefined) {
        this.suggested.set(null);
      }
    }
  }

  protected async saveEntry() {
    const draft = this.draft();

    if (!draft || this.draftInvalid()) {
      return;
    }

    const entry: TrackerEntry = {
      status: draft.status,
      chaptersRead: Number(draft.chaptersRead),
      score: draft.score ? Number(draft.score) : null,
      startDate: draft.startDate || null,
      finishDate: draft.finishDate || null,
      totalChapters: this.entry()?.entry?.totalChapters ?? null,
    };

    await this.trackers.saveEntry(this.connectionId(), entry);
  }

  protected details(result: TrackerWork): string[] {
    return [result.format, result.year?.toString()].filter((value): value is string => !!value);
  }

  protected visibleChanged(visible: boolean) {
    if (!visible) {
      this.closed.emit();
    }
  }

  private focusTerm() {
    queueMicrotask(() => this.term()?.nativeElement.select());
  }
}

function draftOf(entry: TrackerEntry | null): EntryDraft {
  return {
    status: entry?.status ?? 'reading',
    chaptersRead: String(entry?.chaptersRead ?? 0),
    score: entry?.score ? String(entry.score) : '',
    startDate: entry?.startDate ?? '',
    finishDate: entry?.finishDate ?? '',
  };
}
