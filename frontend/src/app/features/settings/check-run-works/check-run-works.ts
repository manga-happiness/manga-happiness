import { LucideExternalLink, LucideLoaderCircle } from '@lucide/angular';
import { Component, inject, input, output } from '@angular/core';
import type { OnInit } from '@angular/core';
import { RouterLink } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { DialogModule } from '@openng/optimus-ui/dialog';
import type { CheckRun } from '../../../core/api/automation.models.js';
import { checkFailure, checkReasonKey } from '../../../core/api/check-reasons.js';
import { mangaRoute } from '../../../core/library/manga-route.js';
import { SourceAvailability } from '../../../core/source-availability/source-availability.js';
import { MangaCover } from '../../../shared/ui/manga-cover/manga-cover.js';
import { CheckRunWorksState } from '../data-access/check-run-works.js';

/** Distance from the end of the list, in pixels, at which the next page starts loading. */
const LOAD_AHEAD = 160;

/**
 * Every work of one chapter check, in a scrollable dialog that loads its pages as it scrolls. It is
 * a report of the run: it lists all the works the run covered and has no status or NSFW filter.
 */
@Component({
  selector: 'app-check-run-works',
  imports: [LucideExternalLink, LucideLoaderCircle, RouterLink, TranslatePipe, ButtonModule, DialogModule, MangaCover],
  providers: [CheckRunWorksState],
  templateUrl: './check-run-works.html',
  styleUrl: './check-run-works.scss',
})
export class CheckRunWorks implements OnInit {
  protected readonly works = inject(CheckRunWorksState);
  protected readonly availability = inject(SourceAvailability);
  readonly run = input.required<CheckRun>();
  readonly closed = output();

  protected readonly route = mangaRoute;
  protected readonly reasonKey = checkReasonKey;
  protected readonly failure = checkFailure;

  ngOnInit() {
    void this.works.open(this.run().id);
  }

  protected scrolled(event: Event) {
    const list = event.target as HTMLElement;

    if (list.scrollTop + list.clientHeight >= list.scrollHeight - LOAD_AHEAD) {
      void this.works.more();
    }
  }

  protected close() {
    this.closed.emit();
  }
}
