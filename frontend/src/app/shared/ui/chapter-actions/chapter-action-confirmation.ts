import type { DestroyRef } from '@angular/core';
import type { Confirmation } from '../confirmation.js';

export function confirmChapterRemoval(confirmation: Confirmation, owner: DestroyRef, name: string) {
  return confirmation.ask(
    {
      header: 'catalog.deleteChapterTitle',
      message: 'catalog.deleteChapterConsequence',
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
