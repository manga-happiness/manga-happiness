import { Injectable } from '@angular/core';
import { LibraryCategories } from './library-categories.js';

@Injectable({ providedIn: 'root' })
export class PersonalCategories extends LibraryCategories {
  protected override readonly personal = true;
}
