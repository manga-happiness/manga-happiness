import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type { Category } from './categories.models.js';
import { request, segment } from './http-request.js';

/** Categories every role reads; curators and administrators change them and assign works. */
@Injectable({ providedIn: 'root' })
export class CategoriesApi {
  private readonly http = inject(HttpClient);

  list(personal = false) {
    return request(this.http.get<Category[]>(this.path(personal)));
  }

  create(name: string, personal = false) {
    return request(this.http.post<Category>(this.path(personal), { name }));
  }

  rename(id: string, name: string, personal = false) {
    return request(this.http.put<Category>(`${this.path(personal)}/${segment(id)}`, { name }));
  }

  remove(id: string, personal = false) {
    return request(this.http.delete<null>(`${this.path(personal)}/${segment(id)}`, { observe: 'body' }));
  }

  assign(libraryId: string, categoryIds: string[], personal = false) {
    return request(
      this.http.put<{ categoryIds: string[] }>(`/api${personal ? '/me' : ''}/library/entries/${segment(libraryId)}/categories`, {
        categoryIds,
      }),
    );
  }

  private path(personal: boolean) {
    return personal ? 'api/me/categories' : 'api/categories';
  }
}
