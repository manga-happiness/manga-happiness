import { Component, DestroyRef, ElementRef, afterNextRender, inject, input, output, signal } from '@angular/core';
import { LucideLoaderCircle } from '@lucide/angular';
import { TranslatePipe } from '@ngx-translate/core';

/**
 * The save bar of a settings or preferences page. It sticks to the bottom of the window while the form scrolls and
 * shows its divider only then; once it reaches its place after the last section it blends in.
 */
@Component({
  selector: 'app-save-bar',
  imports: [LucideLoaderCircle, TranslatePipe],
  templateUrl: './save-bar.html',
  styleUrl: './save-bar.scss',
  host: { '[class.stuck]': 'stuck()' },
})
export class SaveBar {
  readonly busy = input(false);
  readonly disabled = input(false);
  readonly save = output<void>();
  protected readonly stuck = signal(false);

  constructor() {
    const host = inject<ElementRef<HTMLElement>>(ElementRef).nativeElement;
    const destroyRef = inject(DestroyRef);

    afterNextRender(() => {
      if (typeof IntersectionObserver === 'undefined') return;

      // The bar sits 1px below the window edge while stuck, so it is never fully visible then.
      const observer = new IntersectionObserver(([entry]) => this.stuck.set(!!entry && entry.intersectionRatio < 1), {
        threshold: [1],
      });

      observer.observe(host);
      destroyRef.onDestroy(() => observer.disconnect());
    });
  }
}
