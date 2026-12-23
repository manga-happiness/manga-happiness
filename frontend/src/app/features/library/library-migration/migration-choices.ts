import type { WorkMetadata } from '../../../core/api/catalog.models.js';

/** What the work takes from its new source; an unchecked value stays the current one, also through later refreshes. */
export interface MigrationChoices {
  readonly title: boolean;
  readonly cover: boolean;
  readonly description: boolean;
}

/**
 * The choices a confirmation starts with: everything comes from the new source, except what a person
 * chose for the work. Without a stored cover there is none to keep.
 */
export function initialChoices(metadata: WorkMetadata | null | undefined): MigrationChoices {
  return {
    title: !metadata?.titleChosen,
    cover: !keepableCover(metadata) || !metadata?.coverChosen,
    description: !metadata?.descriptionChosen,
  };
}

export function keepableCover(metadata: WorkMetadata | null | undefined): boolean {
  return metadata?.coverStored === true;
}
