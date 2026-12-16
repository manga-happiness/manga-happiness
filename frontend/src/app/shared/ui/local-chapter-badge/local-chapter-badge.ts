import { LucideHardDrive } from '@lucide/angular';
import { Component, input } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { TooltipModule } from '@openng/optimus-ui/tooltip';

/**
 * Marks a local chapter: one a chapter import created because the source does not list it, read
 * only from its download. An icon and a short label (never the colour alone) with a tooltip that
 * explains it. Outside a link it is [focusable], so the tooltip also opens by keyboard and its text
 * is part of the accessible name; inside a link, whose accessible name is its own, it is not.
 */
@Component({
  imports: [LucideHardDrive, TranslatePipe, TooltipModule],
  selector: 'app-local-chapter-badge',
  styleUrl: './local-chapter-badge.scss',
  templateUrl: './local-chapter-badge.html',
})
export class LocalChapterBadge {
  readonly focusable = input(true);
}
