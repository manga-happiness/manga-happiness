import { LucideTriangleAlert } from '@lucide/angular';
import { Component, inject } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { ConfirmDialogModule } from '@openng/optimus-ui/confirmdialog';
import { Confirmation } from '../confirmation.js';

/**
 * The application's single Optimus confirmation dialog, placed once in the shell and opened
 * through `Confirmation.ask`. Header, message and button labels are translation keys rendered
 * while shown, so they follow language changes; source text in parameters is never HTML.
 */
@Component({
  imports: [ConfirmDialogModule, LucideTriangleAlert, TranslatePipe],
  selector: 'app-confirm-dialog',
  styleUrl: './confirm-dialog.scss',
  templateUrl: './confirm-dialog.html',
})
export class ConfirmDialog {
  protected readonly request = inject(Confirmation).request;
}
