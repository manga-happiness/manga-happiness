import { LucideChevronLeft, LucideChevronRight } from '@lucide/angular';
import { Component, input, output } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';

@Component({
  imports: [LucideChevronLeft, LucideChevronRight, TranslatePipe],
  selector: 'app-library-pagination',
  styleUrl: './library-pagination.scss',
  templateUrl: './library-pagination.html',
})
export class LibraryPagination {
  readonly page = input.required<number>();
  readonly hasMore = input(false);
  readonly busy = input(false);
  readonly nextDisabled = input(false);
  readonly label = input('library.pagination');
  readonly pageChange = output<number>();
}
