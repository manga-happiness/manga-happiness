import { DOCUMENT } from '@angular/common';
import { Component, computed, effect, inject, input, signal } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { applicationUrl } from '../../../core/api/application-url.js';

/**
 * Cover served by the application API, with an initial-letter fallback on absence or failure. The
 * server path is resolved against the document base, which carries the deployment prefix.
 */
@Component({
  selector: 'app-manga-cover',
  imports: [TranslatePipe],
  templateUrl: './manga-cover.html',
  styleUrl: './manga-cover.scss',
})
export class MangaCover {
  readonly url = input<string | null>(null);
  readonly title = input.required<string>();
  private readonly document = inject(DOCUMENT);
  protected readonly source = computed(() => {
    const url = this.url();

    return url ? applicationUrl(url, this.document.baseURI) : null;
  });
  protected readonly failed = signal(false);

  constructor() {
    effect(() => {
      this.url();
      this.failed.set(false);
    });
  }
}
