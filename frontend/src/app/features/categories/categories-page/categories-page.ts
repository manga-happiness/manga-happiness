import { Component, inject } from '@angular/core';
import { ActivatedRoute } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { CategoryManager } from '../category-manager/category-manager.js';

/**
 * Category management for the collection selected by the route.
 */
@Component({
  selector: 'app-categories-page',
  imports: [TranslatePipe, CategoryManager],
  templateUrl: './categories-page.html',
  styleUrl: './categories-page.scss',
})
export class CategoriesPage {
  protected readonly personal = inject(ActivatedRoute).snapshot.data['personal'] === true;
}
