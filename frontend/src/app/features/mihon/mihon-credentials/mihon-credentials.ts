import { Component, inject } from '@angular/core';
import { RouterLink } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { MihonImportSession } from '../data-access/mihon-import-session.js';

/**
 * Tracker credentials found in a personal backup: nothing is used before the user asks to check one
 * with the provider and then confirms it as their connection. A credential of another external
 * account keeps the current connection; a refused one points to the ordinary authentication. The
 * secret itself never reaches the screen.
 */
@Component({
  selector: 'app-mihon-credentials',
  imports: [RouterLink, TranslatePipe],
  templateUrl: './mihon-credentials.html',
  styleUrl: './mihon-credentials.scss',
})
export class MihonCredentials {
  protected readonly imports = inject(MihonImportSession);
}
