import { LucideLoaderCircle, LucidePencil, LucideTrash } from '@lucide/angular';
import { Component, DestroyRef, computed, inject, input, signal, type OnInit } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { errorMessage } from '../../../core/api/api-errors.js';
import type { Category } from '../../../core/api/categories.models.js';
import { MAX_CATEGORY_NAME, validCategoryName } from '../../../core/api/categories.models.js';
import { LibraryCategories } from '../../../core/library/library-categories.js';
import { PersonalCategories } from '../../../core/library/personal-categories.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';

/** Curators and administrators create, rename and remove the categories of library works. */
@Component({
  selector: 'app-category-manager',
  imports: [LucideLoaderCircle, LucidePencil, LucideTrash, FormsModule, TranslatePipe, ButtonModule],
  templateUrl: './category-manager.html',
  styleUrl: './category-manager.scss',
})
export class CategoryManager implements OnInit {
  readonly personal = input.required<boolean>();
  private readonly serverCategories = inject(LibraryCategories);
  private readonly personalCategories = inject(PersonalCategories);
  protected readonly directory = computed(() => (this.personal() ? this.personalCategories : this.serverCategories));
  protected readonly categories = computed(() => this.directory().categories());
  private readonly confirmation = inject(Confirmation);
  private readonly destroyRef = inject(DestroyRef);
  protected readonly maxName = MAX_CATEGORY_NAME;
  protected readonly name = signal('');
  protected readonly validName = computed(() => validCategoryName(this.name()));
  /** Category being renamed, with the typed name. */
  protected readonly renaming = signal<{ id: string; name: string } | null>(null);
  /** `new`, or the id of the category being changed. */
  protected readonly busy = signal<string | null>(null);
  protected readonly error = signal('');
  protected readonly status = signal('');
  protected readonly loadError = signal('');

  ngOnInit() {
    void this.load();
  }

  protected async load() {
    this.loadError.set('');

    try {
      await this.directory().reload();
    } catch (error) {
      this.loadError.set(errorMessage(error));
    }
  }

  protected create() {
    if (!this.validName()) {
      return;
    }

    void this.change('new', 'categories.created', async () => {
      await this.directory().create(this.name());
      this.name.set('');
    });
  }

  protected startRename(category: Category) {
    this.renaming.set({ id: category.id, name: category.name });
  }

  protected saveRename() {
    const current = this.renaming();

    if (!current || !validCategoryName(current.name)) {
      return;
    }

    void this.change(current.id, 'categories.renamed', async () => {
      await this.directory().rename(current.id, current.name);
      this.renaming.set(null);
    });
  }

  protected async remove(category: Category) {
    const accepted = await this.confirmation.ask(
      {
        header: 'categories.removeTitle',
        message: this.personal() ? 'categories.personalRemoveMessage' : 'categories.removeMessage',
        params: { name: category.name },
        accept: 'categories.removeAccept',
        reject: 'categories.cancel',
        destructive: true,
      },
      this.destroyRef,
    );

    if (accepted) {
      await this.change(category.id, 'categories.removed', () => this.directory().remove(category.id));
    }
  }

  private async change(id: string, success: string, action: () => Promise<unknown>) {
    this.busy.set(id);
    this.error.set('');
    this.status.set('');

    try {
      await action();
      this.status.set(success);
    } catch (error) {
      this.error.set(errorMessage(error));
    } finally {
      this.busy.set(null);
    }
  }
}
