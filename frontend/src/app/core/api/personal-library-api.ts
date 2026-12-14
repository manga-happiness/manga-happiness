import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type { CategoryIds } from './categories.models.js';
import { request, segment } from './http-request.js';
import type { LibraryPageResult } from './library.models.js';
import type {
  EligibleLibraryPage,
  PersonalLibraryMembership,
  PersonalLibraryPreferences,
  PersonalLibrarySort,
  PersonalLibraryWork,
} from './personal-library.models.js';

@Injectable({ providedIn: 'root' })
export class PersonalLibraryApi {
  private readonly http = inject(HttpClient);

  page(
    query: string,
    categories: readonly string[],
    personalCategories: readonly string[],
    page: number,
    signal: AbortSignal,
    statuses: readonly ChapterStatus[] = [],
    hideNsfw = false,
    sort: PersonalLibrarySort = 'latest-release',
  ) {
    const params = new HttpParams({
      fromObject: {
        q: query,
        categories: categories.join(','),
        personalCategories: personalCategories.join(','),
        page,
        statuses: statuses.join(','),
        hideNsfw,
        sort,
      },
    });

    return request(this.http.get<LibraryPageResult<PersonalLibraryWork>>('api/me/library', { params }), signal);
  }

  membership(id: string, signal?: AbortSignal) {
    return request(this.http.get<PersonalLibraryMembership>(`api/me/library/entries/${segment(id)}`), signal);
  }

  eligible(
    query: string,
    categories: readonly string[],
    page: number,
    signal: AbortSignal,
    statuses: readonly ChapterStatus[] = [],
    hideNsfw = false,
  ) {
    const params = new HttpParams({
      fromObject: { q: query, categories: categories.join(','), page, statuses: statuses.join(','), hideNsfw },
    });

    return request(this.http.get<EligibleLibraryPage>('api/me/library/eligible', { params }), signal);
  }

  add(libraryIds: string[]) {
    return request(this.http.post<void>('api/me/library/entries', { libraryIds }));
  }

  remove(id: string) {
    return request(this.http.delete<void>(`api/me/library/entries/${segment(id)}`));
  }

  preferences() {
    return request(this.http.get<PersonalLibraryPreferences>('api/me/library/preferences'));
  }

  savePreferences(autoAdd: boolean) {
    return request(this.http.put<PersonalLibraryPreferences>('api/me/library/preferences', { autoAdd }));
  }

  defaultCategories() {
    return request(this.http.get<CategoryIds>('api/me/library/default-categories'));
  }

  saveDefaultCategories(categoryIds: readonly string[]) {
    return request(this.http.put<CategoryIds>('api/me/library/default-categories', { categoryIds }));
  }
}
import type { ChapterStatus } from './chapter-status.models.js';
