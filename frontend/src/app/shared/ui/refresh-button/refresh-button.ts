import { LucideRefreshCw } from '@lucide/angular';
import { Component, input, output } from '@angular/core';

/** Icon button that requests a refresh; the owner decides what is reloaded. */
@Component({
  imports: [LucideRefreshCw],
  selector: 'app-refresh-button',
  templateUrl: './refresh-button.html',
  styleUrl: './refresh-button.scss',
})
export class RefreshButton {
  readonly label = input.required<string>();
  readonly busy = input(false);
  /** Compact variant for overlays such as the cover corner. */
  readonly compact = input(false);
  readonly refresh = output<void>();
}
