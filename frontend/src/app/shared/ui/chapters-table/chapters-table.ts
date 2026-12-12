import { DOCUMENT, NgTemplateOutlet } from '@angular/common';
import { Component, inject, input, output, type TemplateRef } from '@angular/core';
import { RouterLink } from '@angular/router';
import { LucideBookOpen, LucideCheck } from '@lucide/angular';
import { TranslatePipe } from '@ngx-translate/core';
import { applicationUrl } from '../../../core/api/application-url.js';

export interface ChapterTableRow {
  title: string;
  coverUrl: string | null;
  route: string;
  chapterName: string | null;
  chapterNumber?: string | null;
  read: boolean;
  state: string;
  page?: number;
}

export interface ChapterTableGroup<T> {
  day: string;
  label: string;
  entries: T[];
}

@Component({
  imports: [NgTemplateOutlet, RouterLink, LucideBookOpen, LucideCheck, TranslatePipe],
  selector: 'app-chapters-table',
  styleUrl: './chapters-table.scss',
  templateUrl: './chapters-table.html',
})
export class ChaptersTable<T> {
  readonly groups = input.required<ChapterTableGroup<T>[]>();
  readonly present = input.required<(entry: T) => ChapterTableRow>();
  readonly keyOf = input.required<(entry: T) => string>();
  readonly actions = input.required<TemplateRef<{ $implicit: T }>>();
  readonly loading = input(false);
  readonly loadError = input('');
  readonly hasMore = input(false);
  readonly loadingLabel = input.required<string>();
  readonly emptyLabel = input.required<string>();
  readonly retryLabel = input.required<string>();
  readonly moreLabel = input.required<string>();
  readonly retry = output<void>();
  readonly loadMore = output<void>();
  private readonly document = inject(DOCUMENT);

  protected coverSource(url: string): string {
    return applicationUrl(url, this.document.baseURI);
  }
}
