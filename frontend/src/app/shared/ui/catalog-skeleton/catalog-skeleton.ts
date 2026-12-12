import { Component, computed, input } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';

const labels = {
  details: 'catalog.refreshingDetails',
  chapters: 'catalog.refreshingChapters',
  results: 'catalog.refreshingSearch',
} as const;

/** Loading placeholder for catalog results, details or chapters; respects reduced motion. */
@Component({
  selector: 'app-catalog-skeleton',
  imports: [TranslatePipe],
  templateUrl: './catalog-skeleton.html',
  styleUrl: './catalog-skeleton.scss',
})
export class CatalogSkeleton {
  readonly kind = input.required<keyof typeof labels>();
  readonly count = input(4);
  protected readonly placeholders = computed(() => Array.from({ length: Math.max(1, Math.min(this.count(), 6)) }, (_, index) => index));
  protected readonly label = computed(() => labels[this.kind()]);
}
