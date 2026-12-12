import { DestroyRef, Injectable, InjectionToken, computed, inject, signal } from '@angular/core';
import { errorMessage } from '../../core/api/api-errors.js';

/** Writes the merged draft of one page in a single request and answers the confirmed state. */
export type PageFormSave = (page: string, body: object) => Promise<unknown>;

/** How the screen that provides {@link PageForm} saves a page. */
export const PAGE_FORM_SAVE = new InjectionToken<PageFormSave>('PAGE_FORM_SAVE');

/** The pages of that screen saved through {@link PageForm}; the others save on their own or not at all. */
export const PAGE_FORM_PAGES = new InjectionToken<ReadonlySet<string>>('PAGE_FORM_PAGES');

interface PagePart {
  ready(): boolean;
  draft(): object | null;
  apply(response: unknown): void;
}

/**
 * The draft of one settings or preferences page. Its sections register their parts; only the page's
 * save bar writes them, all together, and the answer is handed back to every part.
 */
@Injectable()
export class PageForm {
  private readonly write = inject(PAGE_FORM_SAVE);
  private readonly pages = inject(PAGE_FORM_PAGES);
  private readonly parts = signal<readonly PagePart[]>([]);
  private readonly saving = signal(false);
  private readonly feedback = signal<{ parts: readonly PagePart[]; error: string } | null>(null);

  readonly hasPage = (page: string) => this.pages.has(page);
  readonly busy = this.saving.asReadonly();
  readonly ready = computed(() => this.parts().length > 0 && this.parts().every((part) => part.ready()));
  /** The result of the last save of the parts shown now: an empty error means saved. */
  readonly outcome = computed(() => {
    const feedback = this.feedback();

    return feedback?.parts === this.parts() ? feedback : null;
  });

  register(part: PagePart) {
    this.parts.update((parts) => [...parts, part]);

    return () => this.parts.update((parts) => parts.filter((entry) => entry !== part));
  }

  async save(page: string) {
    if (!this.hasPage(page) || this.busy() || !this.ready()) return;

    const parts = this.parts();
    const drafts = parts.map((part) => part.draft());

    if (drafts.includes(null)) {
      this.feedback.set({ parts, error: 'common.saveInvalid' });

      return;
    }

    this.saving.set(true);
    this.feedback.set(null);

    try {
      const response = await this.write(page, Object.assign({}, ...drafts));

      if (parts === this.parts()) {
        for (const part of parts) part.apply(response);

        this.feedback.set({ parts, error: '' });
      }
    } catch (error) {
      this.feedback.set({ parts, error: errorMessage(error) });
    } finally {
      this.saving.set(false);
    }
  }
}

/** A section owns its draft and supplies it only when the page's save bar is pressed. */
export function registerPagePart<Result>(ready: () => boolean, draft: () => object | null, apply: (result: Result) => void) {
  const form = inject(PageForm, { optional: true });

  if (form) {
    inject(DestroyRef).onDestroy(form.register({ ready, draft, apply: (response) => apply(response as Result) }));
  }
}
