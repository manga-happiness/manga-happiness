import { SettingsSection } from '../../../shared/ui/settings-section/settings-section.js';
import { PageForm, registerPagePart } from '../../../shared/ui/page-form.js';
import { LucideDownload, LucideLoaderCircle, LucideTrash2 } from '@lucide/angular';
import { NgTemplateOutlet } from '@angular/common';
import { Component, DestroyRef, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { TagModule } from '@openng/optimus-ui/tag';
import {
  COVERS_GROUP,
  INTERVAL_RANGE,
  RETENTION_RANGE,
  SECRETS_GROUP,
  groupBlocked,
  normalizeGroups,
  toggleGroup,
  type BackupGroupInfo,
  type BackupSettingsDraft,
  type StoredBackup,
} from '../../../core/api/backups.models.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { UiBytes } from '../../../shared/presentation/ui-bytes.js';
import { UiDate } from '../../../shared/presentation/ui-date.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { PasswordField } from '../../../shared/ui/password-field/password-field.js';
import { BackupsState } from '../data-access/backups.js';

/** Manual and automatic backups and the entry point for restoration. */
@Component({
  selector: 'app-backup-settings',
  imports: [
    SettingsSection,
    LucideDownload,
    LucideLoaderCircle,
    LucideTrash2,
    FormsModule,
    NgTemplateOutlet,
    RouterLink,
    TranslatePipe,
    ButtonModule,
    TagModule,
    PasswordField,
    UiBytes,
    UiDate,
  ],
  providers: [BackupsState],
  templateUrl: './backup-settings.html',
  styleUrl: './backup-settings.scss',
})
export class BackupSettings {
  protected readonly state = inject(BackupsState);
  private readonly runtime = inject(RuntimeStatus);
  private readonly confirmation = inject(Confirmation);
  private readonly destroyRef = inject(DestroyRef);

  protected readonly intervalRange = INTERVAL_RANGE;
  protected readonly retentionRange = RETENTION_RANGE;
  protected readonly coversGroup = COVERS_GROUP;

  /** The groups and password of a backup made now; the password is never stored. */
  protected readonly manual = signal<string[]>([]);
  protected readonly manualPassword = signal('');
  /** The password of the automatic backups, when the administrator types a new one. */
  protected readonly schedulePassword = signal('');
  protected readonly removePassword = signal(false);
  private disabledForPasswordRemoval = false;
  protected readonly scheduleError = signal('');
  protected readonly schedule = signal<BackupSettingsDraft | null>(null);

  protected readonly overview = this.state.overview;
  readonly sectionsReady = computed(() => this.overview() !== null || !!this.state.loadError());
  protected readonly groups = this.state.groups;
  protected readonly busy = this.state.busy;
  protected readonly manualBackups = computed(() => (this.overview()?.backups ?? []).filter((backup) => backup.origin === 'MANUAL'));
  protected readonly automaticBackups = computed(() => (this.overview()?.backups ?? []).filter((backup) => backup.origin === 'AUTOMATIC'));
  /** Readable secrets in a backup without a password: warned, never blocked. */
  protected readonly secretsReadable = computed(() => this.manual().includes(SECRETS_GROUP) && !this.manualPassword());
  protected readonly scheduleSecretsReadable = computed(() => {
    const draft = this.schedule();

    return !!draft && draft.groups.includes(SECRETS_GROUP) && !draft.usePassword;
  });
  protected readonly scheduleValid = computed(() => {
    const draft = this.schedule();

    return (
      !!draft &&
      draft.groups.length > 0 &&
      Number.isInteger(draft.intervalHours) &&
      draft.intervalHours >= INTERVAL_RANGE.min &&
      draft.intervalHours <= INTERVAL_RANGE.max &&
      Number.isInteger(draft.retention) &&
      draft.retention >= RETENTION_RANGE.min &&
      draft.retention <= RETENTION_RANGE.max
    );
  });

  constructor() {
    const form = inject(PageForm, { optional: true });

    registerPagePart(
      () => this.schedule() !== null && !this.busy(),
      () => this.backupDraft(),
      ({ schedule, passwordSet }: { schedule: NonNullable<ReturnType<BackupsState['overview']>>['settings']; passwordSet: boolean }) => {
        this.state.applySettings(schedule, passwordSet);
        this.schedulePassword.set('');
        this.removePassword.set(false);
        this.disabledForPasswordRemoval = false;
        this.scheduleError.set('');
        this.resetSchedule();
      },
    );
    void this.state.load().then(() => this.fill());
    // Changes made elsewhere (a scheduled run, an automatic deactivation) reach this page.
    const stop = this.runtime.onBackupChange(() => {
      if (!form?.busy()) void this.state.load();
    });

    this.destroyRef.onDestroy(stop);
  }

  /** The forms start from the server once; later edits stay the administrator's. */
  private fill() {
    const overview = this.overview();

    if (!overview) {
      return;
    }

    if (!this.manual().length) {
      this.manual.set(normalizeGroups(overview.settings.groups, overview.groups));
    }

    if (!this.schedule()) {
      this.resetSchedule();
    }
  }

  protected checked(selection: readonly string[], group: BackupGroupInfo) {
    return selection.includes(group.id);
  }

  protected blocked(selection: readonly string[], group: BackupGroupInfo) {
    return groupBlocked(group, selection);
  }

  protected toggleManual(group: string, checked: boolean) {
    this.manual.update((current) => toggleGroup(current, group, checked, this.groups()));
  }

  protected toggleScheduled(group: string, checked: boolean) {
    this.schedule.update((draft) => (draft ? { ...draft, groups: toggleGroup(draft.groups, group, checked, this.groups()) } : draft));
  }

  protected editSchedule(patch: Partial<BackupSettingsDraft>) {
    this.schedule.update((draft) => (draft ? { ...draft, ...patch } : draft));
  }

  protected resetSchedule() {
    const overview = this.overview();

    if (overview) {
      const settings = overview.settings;

      this.schedule.set({
        groups: normalizeGroups(settings.groups, overview.groups),
        intervalHours: settings.intervalHours,
        usePassword: settings.usePassword,
        enabled: settings.enabled,
        retention: settings.retention,
      });
    }
  }

  protected async create() {
    if (await this.state.create(this.manual(), this.manualPassword() || null)) {
      this.manualPassword.set('');
    }
  }

  protected async removeSchedulePassword() {
    if (this.removePassword()) {
      this.removePassword.set(false);

      if (this.disabledForPasswordRemoval) this.editSchedule({ enabled: true });
      this.disabledForPasswordRemoval = false;

      return;
    }

    const accepted = await this.confirmation.ask(
      {
        header: 'backups.schedule.removePasswordTitle',
        message: 'backups.schedule.removePasswordMessage',
        accept: 'backups.schedule.removePassword',
        reject: 'backups.cancel',
        destructive: true,
      },
      this.destroyRef,
    );

    if (accepted) {
      this.removePassword.set(true);
      this.schedulePassword.set('');
      const schedule = this.schedule();

      this.disabledForPasswordRemoval = !!schedule?.enabled && schedule.usePassword;

      if (this.disabledForPasswordRemoval) this.editSchedule({ enabled: false });
    }
  }

  private backupDraft() {
    const schedule = this.schedule();

    if (!schedule || !this.scheduleValid()) {
      this.scheduleError.set('backups.schedule.invalidDraft');

      return null;
    }

    const value = this.schedulePassword();

    if (schedule.enabled && schedule.usePassword && !value && (this.removePassword() || !this.overview()?.passwordSet)) {
      this.scheduleError.set('backups.schedule.usePasswordMissing');

      return null;
    }

    this.scheduleError.set('');
    const password = this.removePassword() ? { mode: 'REMOVE' } : value ? { mode: 'REPLACE', value } : { mode: 'KEEP' };

    return { schedule, password };
  }

  protected async remove(backup: StoredBackup) {
    const accepted = await this.confirmation.ask(
      {
        header: 'backups.list.removeTitle',
        message: 'backups.list.removeMessage',
        params: { name: backup.id },
        accept: 'backups.list.remove',
        reject: 'backups.cancel',
        destructive: true,
      },
      this.destroyRef,
    );

    if (accepted) {
      void this.state.remove(backup.id);
    }
  }

  protected download(backup: StoredBackup) {
    return this.state.downloadUrl(backup.id);
  }

  protected groupNames(ids: readonly string[]) {
    return ids.map((id) => `backups.groups.${id}`);
  }
}
