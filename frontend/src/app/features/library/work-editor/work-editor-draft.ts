import type { Details, WorkMetadataEdit } from '../../../core/api/catalog.models.js';
import { foldedTitle } from '../../../core/library/folded-title.js';

export const MAX_TITLE = 500;
export const MAX_DESCRIPTION = 20_000;

/** What the editor shows while a person edits a work; a field that follows the source shows its value. */
export interface WorkDraft {
  readonly title: string;
  readonly followTitle: boolean;
  readonly description: string;
  readonly followDescription: boolean;
  readonly titles: readonly string[];
}

export function draftOf(details: Details): WorkDraft {
  const metadata = details.metadata;

  return {
    title: details.manga.title,
    followTitle: !metadata?.titleChosen,
    description: details.manga.description ?? '',
    followDescription: !metadata?.descriptionChosen,
    titles: details.alternativeTitles ?? [],
  };
}

export type TitleRefusal = 'workEditor.nameRequired' | 'workEditor.nameExists';

/** The draft with [name] among its alternative names, or why it cannot be added. */
export function withTitle(draft: WorkDraft, name: string): WorkDraft | TitleRefusal {
  const text = name.trim();

  if (!text) {
    return 'workEditor.nameRequired';
  }

  if ([draft.title, ...draft.titles].some((title) => foldedTitle(title) === foldedTitle(text))) {
    return 'workEditor.nameExists';
  }

  return { ...draft, titles: [...draft.titles, text] };
}

/** Whether saving [draft] would change what [base] shows or follows. */
export function changed(base: WorkDraft, draft: WorkDraft): boolean {
  return JSON.stringify(base) !== JSON.stringify(draft);
}

export function editOf(draft: WorkDraft, revision: number): WorkMetadataEdit {
  return {
    revision,
    title: draft.followTitle ? null : draft.title.trim(),
    description: draft.followDescription ? null : draft.description,
    alternativeTitles: [...draft.titles],
  };
}
