import { Component, DestroyRef, computed, effect, inject, input, output, signal, untracked } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { errorMessage } from '../../../core/api/api-errors.js';
import { LibraryCategories } from '../../../core/library/library-categories.js';
import { PersonalCategories } from '../../../core/library/personal-categories.js';
import { CategoryMultiSelect } from '../../../shared/ui/category-multi-select/category-multi-select.js';

/**
 * A category draft is applied when its selector closes.
 */
@Component({
  selector: 'app-work-categories',
  imports: [TranslatePipe, CategoryMultiSelect],
  templateUrl: './work-categories.html',
  styleUrl: './work-categories.scss',
})
export class WorkCategories {
  readonly libraryId = input.required<string>();
  readonly assigned = input<readonly string[]>([]);
  readonly editable = input(false);
  readonly personal = input(false);
  readonly saved = output<string[]>();
  private readonly serverCategories = inject(LibraryCategories);
  private readonly personalCategories = inject(PersonalCategories);
  protected readonly categories = computed(() => (this.personal() ? this.personalCategories : this.serverCategories));
  protected readonly label = computed(() => (this.personal() ? 'categories.personalTitle' : 'categories.navigation'));
  private readonly selectionState = signal<readonly string[]>([]);
  private readonly savingState = signal(false);
  private readonly errorState = signal('');
  private readonly loadErrorState = signal('');
  protected readonly selection = this.selectionState.asReadonly();
  protected readonly saving = this.savingState.asReadonly();
  protected readonly error = this.errorState.asReadonly();
  protected readonly loadError = this.loadErrorState.asReadonly();
  private readonly destroyRef = inject(DestroyRef);
  protected readonly names = computed(() => {
    const byId = this.categories().byId();

    return this.assigned()
      .map((id) => byId.get(id)?.name)
      .filter((name): name is string => !!name);
  });
  private readonly changed = computed(() => {
    const current = new Set(this.assigned());
    const chosen = this.selection();

    return chosen.length !== current.size || chosen.some((id) => !current.has(id));
  });
  private operation = 0;

  constructor() {
    this.destroyRef.onDestroy(() => this.operation++);
    effect(() => {
      const assigned = this.assigned();

      this.libraryId();
      untracked(() => {
        this.operation++;
        this.selectionState.set([...assigned]);
        this.errorState.set('');
        this.savingState.set(false);
      });
    });
    effect(() => {
      const directory = this.categories();

      untracked(() => {
        if (!directory.loaded()) {
          void this.load();
        }
      });
    });
  }

  protected async load() {
    this.loadErrorState.set('');

    try {
      await this.categories().reload();
    } catch (error) {
      if (!this.destroyRef.destroyed) {
        this.loadErrorState.set(errorMessage(error));
      }
    }
  }

  protected select(ids: readonly string[]) {
    this.selectionState.set(ids);
  }

  protected async save() {
    if (this.saving() || !this.editable() || !this.changed()) {
      return;
    }

    const operation = ++this.operation;
    const id = this.libraryId();
    const current = () => operation === this.operation && this.libraryId() === id;

    this.savingState.set(true);
    this.errorState.set('');

    try {
      const saved = await this.categories().assign(id, [...this.selection()]);

      if (current()) {
        this.saved.emit(saved);
      }
    } catch (error) {
      if (current()) {
        this.errorState.set(errorMessage(error));
      }
    } finally {
      if (current()) {
        this.savingState.set(false);
      }
    }
  }
}
