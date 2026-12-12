import { DOCUMENT } from '@angular/common';
import { Component, ElementRef, afterRenderEffect, inject, input, signal, viewChild } from '@angular/core';
import { RouterLink } from '@angular/router';
import { LucideChevronDown } from '@lucide/angular';
import { TranslatePipe } from '@ngx-translate/core';
import type { PageGroup } from './page-location.js';

/**
 * The layout of a settings screen: a grouped vertical menu of pages (a "Sections" button on narrow
 * screens), the title and introduction of the current page, its sections and, last, its save bar.
 * Changing page or section moves focus to the new title or section once it is rendered.
 */
@Component({
  selector: 'app-settings-layout',
  imports: [RouterLink, LucideChevronDown, TranslatePipe],
  templateUrl: './settings-layout.html',
  styleUrl: './settings-layout.scss',
})
export class SettingsLayout {
  private readonly document = inject(DOCUMENT);
  private readonly heading = viewChild<ElementRef<HTMLElement>>('heading');
  /** The groups of the menu, in order. */
  readonly groups = input.required<readonly PageGroup[]>();
  /** The current page. */
  readonly page = input.required<string>();
  /** The section a link opens, when it has one. */
  readonly fragment = input<string | undefined>(undefined);
  /** Whether the section a link opens is rendered and can take focus. */
  readonly fragmentReady = input(true);
  /** Translation key prefix of page names, such as `settings.pages.`. */
  readonly pageLabels = input.required<string>();
  /** Translation key prefix of page introductions. */
  readonly pageIntros = input.required<string>();
  /** The translated title of a subpage, replacing the page name. */
  readonly title = input('');
  /** The translated introduction of a subpage, replacing the page one. */
  readonly intro = input('');
  /** Translation key of the accessible name of the menu. */
  readonly menuLabel = input.required<string>();
  /** The id of the menu, unique in the document. */
  readonly menuId = input.required<string>();
  /** The id of the page title, unique in the document. */
  readonly titleId = input.required<string>();
  /** Keeps the sections out of reach while the page is being saved. */
  readonly busy = input(false);

  protected readonly menuOpen = signal(false);
  private previousDestination: string | undefined;

  constructor() {
    afterRenderEffect(() => {
      const page = this.page();
      const fragment = this.fragment();
      const heading = this.heading()?.nativeElement;
      const destination = `${page}#${fragment ?? ''}#${this.title()}`;

      if (!heading || this.previousDestination === destination || (fragment && !this.fragmentReady())) {
        return;
      }

      const initialPage = this.previousDestination === undefined;

      this.previousDestination = destination;
      this.menuOpen.set(false);

      if (fragment || !initialPage) {
        this.focus(fragment);
      }
    });
  }

  protected choose(event: MouseEvent, page: string) {
    if (event.button !== 0 || event.ctrlKey || event.metaKey || event.shiftKey || event.altKey) {
      return;
    }

    this.menuOpen.set(false);

    if (this.page() === page && !this.fragment() && !this.title()) {
      this.focus();
    }
  }

  /**
   * Moves focus to the section a link opens, scrolled to the top, or to the page title. The title
   * keeps the reader's scroll: the window moves only when the title is out of sight.
   */
  private focus(fragment?: string) {
    const section = fragment ? this.document.getElementById(fragment) : null;
    const target = section ?? this.heading()?.nativeElement;

    target?.focus({ preventScroll: true });
    target?.scrollIntoView({ block: section ? 'start' : 'nearest' });
  }
}
