import { Component, input } from '@angular/core';

let nextHeading = 0;

/**
 * One section of a settings or preferences page: a panel titled by a heading without icon and an
 * optional description. The host is the region itself, so callers keep their own classes on it and
 * project the controls; an anchor makes it a target of in-page links.
 */
@Component({
  selector: 'app-settings-section',
  templateUrl: './settings-section.html',
  styleUrl: './settings-section.scss',
  host: {
    class: 'panel',
    role: 'region',
    '[attr.aria-labelledby]': 'headingId()',
    '[attr.id]': 'anchor() || null',
    '[attr.tabindex]': 'anchor() ? -1 : null',
  },
})
export class SettingsSection {
  /** The translated heading. */
  readonly heading = input.required<string>();
  /** The translated description, shown under the heading. */
  readonly description = input('');
  /** The id of the heading, for tests and links that name it. */
  readonly headingId = input(`settings-section-${++nextHeading}`);
  /** The fragment that opens this section. */
  readonly anchor = input('');
}
