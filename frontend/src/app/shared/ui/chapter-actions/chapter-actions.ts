import { LucideCheck, LucideCircleCheck, LucideDownload, LucideEllipsisVertical, LucideRotateCcw } from '@lucide/angular';
import { Component, input, output } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import type { MenuItem } from '@openng/optimus-ui/api';
import { TieredMenu } from '@openng/optimus-ui/tieredmenu';
import { TooltipModule } from '@openng/optimus-ui/tooltip';
import type { UpdateDownloadState } from '../../../core/api/chapter-updates.models.js';

let nextMenuId = 0;

@Component({
  imports: [
    LucideCheck,
    LucideCircleCheck,
    LucideDownload,
    LucideEllipsisVertical,
    LucideRotateCcw,
    TranslatePipe,
    TieredMenu,
    TooltipModule,
  ],
  selector: 'app-chapter-actions',
  styleUrl: './chapter-actions.scss',
  templateUrl: './chapter-actions.html',
})
export class ChapterActions {
  readonly chapterName = input.required<string>();
  readonly read = input(false);
  readonly markDisabled = input(false);
  readonly showDownload = input(true);
  readonly downloadState = input<UpdateDownloadState>('NOT_DOWNLOADED');
  readonly percent = input<number | null>(null);
  readonly queuedOnly = input(false);
  readonly available = input(true);
  readonly canDownload = input(false);
  readonly canDeleteDownloads = input(false);
  readonly canCancelDownloads = input(false);
  readonly removeDisabled = input(false);
  readonly cancelDisabled = input(false);
  readonly menuItems = input<MenuItem[]>([]);
  readonly markReading = output<boolean>();
  readonly requestDownload = output<void>();
  readonly requestRemoval = output<void>();
  readonly requestCancellation = output<void>();
  readonly menuOpen = output<void>();
  protected readonly menuId = `chapter-actions-${++nextMenuId}`;

  protected openMenu(event: Event, menu: TieredMenu) {
    if (!menu.visible) this.menuOpen.emit();
    menu.toggle(event);
  }
}
