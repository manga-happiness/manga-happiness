import type { DestroyRef } from '@angular/core';
import type { Confirmation } from '../confirmation.js';

/** Confirms deleting a chapter's files; a [local] chapter is its only copy and leaves the work with them. */
export function confirmChapterRemoval(confirmation: Confirmation, owner: DestroyRef, name: string, local = false) {
  return confirmation.ask(
    {
      header: 'catalog.deleteChapterTitle',
      message: local ? 'catalog.deleteLocalChapterConsequence' : 'catalog.deleteChapterConsequence',
      params: { name },
      accept: 'catalog.deleteChapter',
      reject: 'catalog.cancelChapterRemoval',
      destructive: true,
    },
    owner,
  );
}

export function confirmChapterCancellation(confirmation: Confirmation, owner: DestroyRef, name: string) {
  return confirmation.ask(
    {
      header: 'catalog.cancelDownloadTitle',
      message: 'catalog.cancelDownloadConsequence',
      params: { name },
      accept: 'catalog.cancelDownload',
      reject: 'catalog.keepDownload',
      destructive: true,
    },
    owner,
  );
}
