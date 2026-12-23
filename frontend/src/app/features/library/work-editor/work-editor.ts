import { LucideLoaderCircle, LucidePlus, LucideRotateCcw, LucideX } from '@lucide/angular';
import { Component, DestroyRef, ElementRef, computed, inject, input, output, signal, viewChild } from '@angular/core';
import type { OnInit } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { DialogModule } from '@openng/optimus-ui/dialog';
import { errorMessage } from '../../../core/api/api-errors.js';
import type { Details } from '../../../core/api/catalog.models.js';
import { LibraryApi } from '../../../core/api/library-api.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { MAX_DESCRIPTION, MAX_TITLE, changed, draftOf, editOf, withTitle, type WorkDraft } from './work-editor-draft.js';

/**
 * The dialog where curators and administrators choose the name, the description and the alternative
 * names of a library work, for every account. Each of the first two can return to the source's
 * value and follow it again. One **Salvar** writes everything; when another edit came first nothing
 * is written, what was typed stays and the person may load the current values.
 */
@Component({
  selector: 'app-work-editor',
  imports: [LucideLoaderCircle, LucidePlus, LucideRotateCcw, LucideX, FormsModule, TranslatePipe, ButtonModule, DialogModule],
  templateUrl: './work-editor.html',
  styleUrl: './work-editor.scss',
})
export class WorkEditor implements OnInit {
  /** The work as it was when the dialog opened; later refreshes of the page never replace what is typed. */
  readonly data = input.required<Details>();
  readonly saved = output<Details>();
  readonly cancelled = output<void>();
  private readonly api = inject(LibraryApi);
  private readonly confirmation = inject(Confirmation);
  private readonly destroyRef = inject(DestroyRef);
  private readonly addField = viewChild<ElementRef<HTMLInputElement>>('addField');
  private readonly baseState = signal<Details | null>(null);
  private readonly draftState = signal<WorkDraft | null>(null);
  private readonly savingState = signal(false);
  private readonly errorState = signal('');
  private readonly conflictState = signal(false);
  private readonly addErrorState = signal('');
  /** The dialog hides itself when it is dismissed; it comes back when the person keeps editing. */
  protected readonly visible = signal(true);
  protected readonly maxTitle = MAX_TITLE;
  protected readonly maxDescription = MAX_DESCRIPTION;
  protected readonly draft = this.draftState.asReadonly();
  protected readonly saving = this.savingState.asReadonly();
  protected readonly error = this.errorState.asReadonly();
  /** Another edit came first: the typed values stay until the person loads the current ones. */
  protected readonly conflict = this.conflictState.asReadonly();
  protected readonly addError = this.addErrorState.asReadonly();
  /** The alternative name being typed, not in the list yet. */
  protected readonly added = signal('');
  protected readonly titleMissing = computed(() => !this.draftState()?.title.trim());
  /** The source's name, while the draft shows another one. */
  protected readonly sourceTitle = computed(() => {
    const source = this.baseState()?.metadata?.sourceTitle;

    return source && !this.draftState()?.followTitle ? source : null;
  });
  /** Whether the draft shows a description of its own, so the source's can be shown and returned to. */
  protected readonly ownDescription = computed(() => this.draftState()?.followDescription === false);
  protected readonly sourceDescription = computed(() => this.baseState()?.metadata?.sourceDescription ?? '');

  ngOnInit() {
    this.start(this.data());
  }

  protected edit(patch: Partial<WorkDraft>) {
    this.draftState.update((draft) => (draft ? { ...draft, ...patch } : draft));
  }

  protected followTitle() {
    this.edit({ title: this.baseState()?.metadata?.sourceTitle ?? '', followTitle: true });
  }

  protected followDescription() {
    this.edit({ description: this.sourceDescription(), followDescription: true });
  }

  protected typeAdded(value: string) {
    this.added.set(value);
    this.addErrorState.set('');
  }

  /** Puts the typed name in the list; false when it cannot be there. */
  protected add(): boolean {
    const draft = this.draftState();
    const next = draft && withTitle(draft, this.added());

    if (!next || typeof next === 'string') {
      this.addErrorState.set(next ?? '');

      return false;
    }

    this.draftState.set(next);
    this.added.set('');
    this.addErrorState.set('');

    return true;
  }

  /** Enter in the field adds the name instead of saving the whole dialog. */
  protected addByKeyboard(event: Event) {
    event.preventDefault();
    this.add();
  }

  protected remove(title: string) {
    this.edit({ titles: this.draftState()?.titles.filter((value) => value !== title) ?? [] });
    // The removed button had the focus.
    this.addField()?.nativeElement.focus();
  }

  protected async save() {
    // A name still being typed is part of what the person wants to save.
    if (this.savingState() || this.titleMissing() || (this.added().trim() && !this.add())) {
      return;
    }

    const base = this.baseState();
    const draft = this.draftState();

    if (!base?.metadata || !draft) {
      return;
    }

    this.savingState.set(true);
    this.errorState.set('');
    this.conflictState.set(false);

    try {
      const details = await this.api.editMetadata(base.manga.libraryId!, editOf(draft, base.metadata.revision));

      if (!this.destroyRef.destroyed) {
        this.saved.emit(details);
      }
    } catch (error) {
      if (!this.destroyRef.destroyed) {
        this.conflictState.set(error instanceof HttpErrorResponse && error.error?.code === 'STALE_WORK_METADATA');
        this.errorState.set(errorMessage(error));
      }
    } finally {
      if (!this.destroyRef.destroyed) {
        this.savingState.set(false);
      }
    }
  }

  /** Replaces what was typed with the values another edit saved. */
  protected async reload() {
    const manga = this.data().manga;

    this.savingState.set(true);

    try {
      const details = await this.api.resolve(manga.librarySourceId ?? manga.sourceId, manga.libraryId!);

      if (!this.destroyRef.destroyed) {
        this.start(details);
      }
    } catch (error) {
      if (!this.destroyRef.destroyed) {
        this.errorState.set(errorMessage(error));
      }
    } finally {
      if (!this.destroyRef.destroyed) {
        this.savingState.set(false);
      }
    }
  }

  /** Escape or the close button already hid the dialog when this arrives. */
  protected async visibleChanged(visible: boolean) {
    if (visible) {
      return;
    }

    this.visible.set(false);

    if (!(await this.close()) && !this.destroyRef.destroyed) {
      this.visible.set(true);
    }
  }

  /** Leaves without saving, after asking when something would be lost; false when the person stays. */
  protected async close(): Promise<boolean> {
    if (this.savingState()) {
      return false;
    }

    const base = this.baseState();
    const draft = this.draftState();
    const discarding = !!this.added().trim() || (!!base && !!draft && changed(draftOf(base), draft));

    if (
      discarding &&
      !(await this.confirmation.ask(
        {
          header: 'workEditor.discardTitle',
          message: 'workEditor.discardMessage',
          accept: 'workEditor.discard',
          reject: 'workEditor.keepEditing',
          destructive: true,
        },
        this.destroyRef,
      ))
    ) {
      return false;
    }

    this.cancelled.emit();

    return true;
  }

  private start(details: Details) {
    this.baseState.set(details);
    this.draftState.set(draftOf(details));
    this.added.set('');
    this.addErrorState.set('');
    this.errorState.set('');
    this.conflictState.set(false);
  }
}
