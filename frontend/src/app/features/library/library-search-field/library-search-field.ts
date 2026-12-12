import { LucideSearch, LucideX } from '@lucide/angular';
import { Component, input, model } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';

@Component({
  imports: [LucideSearch, LucideX, TranslatePipe],
  selector: 'app-library-search-field',
  styleUrl: './library-search-field.scss',
  templateUrl: './library-search-field.html',
})
export class LibrarySearchField {
  readonly inputId = input.required<string>();
  readonly maxLength = input<number>();
  readonly value = model('');
}
