import { LucideEye, LucideEyeOff } from '@lucide/angular';
import { Component, input, model } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { SelectButtonModule } from '@openng/optimus-ui/selectbutton';

let next = 0;

/**
 * The NSFW filter every list of works offers, apart from the status filter: a labelled field with
 * the choice between hiding and showing NSFW works, sized like the other filters. The screen starts
 * it from the user's preference and owns its value; [hidden] reports how many items of the shown
 * page or list it hid, so a page emptied by the filter still says why. [labelled] hides the field
 * label where the list has no labels above its filters.
 */
@Component({
  selector: 'app-nsfw-toggle',
  imports: [FormsModule, LucideEye, LucideEyeOff, SelectButtonModule, TranslatePipe],
  templateUrl: './nsfw-toggle.html',
  styleUrl: './nsfw-toggle.scss',
})
export class NsfwToggle {
  readonly hide = model(true);
  readonly hidden = input(0);
  readonly disabled = input(false);
  readonly labelled = input(true);
  protected readonly labelId = `nsfw-toggle-${++next}`;
  protected readonly options = [
    { value: true, short: 'nsfw.toggle.hide', long: 'nsfw.toggle.hideNsfw' },
    { value: false, short: 'nsfw.toggle.show', long: 'nsfw.toggle.showNsfw' },
  ];

  protected change(value: boolean | null): void {
    if (value !== null) this.hide.set(value);
  }
}
