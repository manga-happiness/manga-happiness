import { LucideEye, LucideEyeOff } from '@lucide/angular';
import { Component, input, model } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { PasswordModule } from '@openng/optimus-ui/password';
import type { RepositoryHeader } from '../../../core/api/source-management.models.js';

/** Editable repository HTTP headers; values use a masked input with an accessible toggle. */
@Component({
  selector: 'app-repository-headers-editor',
  imports: [LucideEye, LucideEyeOff, FormsModule, TranslatePipe, PasswordModule],
  templateUrl: './repository-headers-editor.html',
  styleUrl: './repository-headers-editor.scss',
})
export class RepositoryHeadersEditor {
  readonly headers = model.required<RepositoryHeader[]>();
  readonly prefix = input.required<string>();
  readonly disabled = input(false);

  /** Updates one field from the latest model value, so consecutive edits are never lost. */
  patch(index: number, field: 'name' | 'value', value: string) {
    this.headers.update((headers) => headers.map((header, i) => (i === index ? { ...header, [field]: value } : header)));
  }

  add() {
    this.headers.update((headers) => [...headers, { name: '', value: '' }]);
  }

  remove(index: number) {
    this.headers.update((headers) => headers.filter((_header, i) => i !== index));
  }
}
