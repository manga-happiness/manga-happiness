import { SettingsSection } from '../../../shared/ui/settings-section/settings-section.js';
import { Component, computed, inject, input, model } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { ToggleSwitchModule } from '@openng/optimus-ui/toggleswitch';
import type { AutomaticRemoval, RemovalMode } from '../../../core/api/automation.models.js';
import { REMOVAL_OFFSETS, removalValid } from '../../../core/api/automation.models.js';
import { AuthSession } from '../../../core/auth/auth-session.js';
import { LibraryCategories } from '../../../core/library/library-categories.js';
import { CategoryRuleEditor } from '../../../shared/ui/category-rule-editor/category-rule-editor.js';

/**
 * Automatic removal of downloaded files: after a manual read mark, after reading by every user of
 * a list at a chosen position, tracker marks, chapters gone from the source and categories. Saved
 * by the automation tab.
 */
@Component({
  selector: 'app-removal-settings',
  imports: [SettingsSection, FormsModule, TranslatePipe, ToggleSwitchModule, CategoryRuleEditor],
  templateUrl: './removal-settings.html',
  styleUrl: './removal-settings.scss',
})
export class RemovalSettings {
  private readonly auth = inject(AuthSession);
  protected readonly categories = inject(LibraryCategories);
  protected readonly offsets = REMOVAL_OFFSETS;
  readonly value = model.required<AutomaticRemoval>();
  readonly disabled = input(false);
  /** Saving the rule after reading needs at least one user. */
  protected readonly valid = computed(() => removalValid(this.value()));

  protected change(patch: Partial<AutomaticRemoval>) {
    this.value.set({ ...this.value(), ...patch });
  }

  /** Turning the rule on starts its list with the signed-in user. */
  protected chooseMode(mode: RemovalMode) {
    const current = this.value();
    const me = this.auth.currentUser()?.id;

    this.change({ afterReading: mode, users: mode === 'USERS' && current.users.length === 0 && me ? [me] : current.users });
  }

  protected toggleUser(id: string) {
    const users = this.value().users;

    this.change({ users: users.includes(id) ? users.filter((user) => user !== id) : [...users, id] });
  }
}
