import { LucideLoaderCircle, LucideUpload } from '@lucide/angular';
import { Component, DestroyRef, computed, inject, signal } from '@angular/core';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import type { MihonKind, MihonOffer } from '../../../core/api/mihon.models.js';
import { UiNumber } from '../../../shared/presentation/ui-number.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { MihonImportSession } from '../data-access/mihon-import-session.js';
import { MihonCredentials } from '../mihon-credentials/mihon-credentials.js';
import { MihonReport } from '../mihon-report/mihon-report.js';
import { MihonReview } from '../mihon-review/mihon-review.js';

/**
 * A Mihon import: into the caller's own collection (`/my-library/mihon/import`, every role) or into
 * the shared server catalog (`/server-library/mihon/import`, curators and administrators). The
 * durable session decides the step: upload, conversion, review, application and report. Both
 * imports merge and never replace, which the screen says before anything is sent.
 */
@Component({
  selector: 'app-mihon-import-page',
  imports: [
    LucideLoaderCircle,
    LucideUpload,
    RouterLink,
    TranslatePipe,
    ButtonModule,
    UiNumber,
    MihonReview,
    MihonCredentials,
    MihonReport,
  ],
  providers: [MihonImportSession],
  templateUrl: './mihon-import-page.html',
  styleUrl: './mihon-import-page.scss',
})
export class MihonImportPage {
  protected readonly imports = inject(MihonImportSession);
  private readonly confirmation = inject(Confirmation);
  private readonly destroyRef = inject(DestroyRef);
  protected readonly kind: MihonKind = inject(ActivatedRoute).snapshot.data['kind'] === 'server' ? 'server' : 'personal';
  private readonly fileState = signal<File | null>(null);
  protected readonly file = this.fileState.asReadonly();
  private readonly installedState = signal<ReadonlySet<string>>(new Set());
  protected readonly installed = this.installedState.asReadonly();
  protected readonly back = this.kind === 'server' ? '/server-library' : '/my-library';
  /** Works whose conversion already answered, out of all works, while the session converts. */
  protected readonly converted = computed(() => {
    const works = this.imports.session()?.works ?? [];

    return works.filter((work) => work.state !== 'PENDING' || work.reason !== null).length;
  });
  protected readonly unresolvedSources = computed(() => {
    const session = this.imports.session();
    const pendingSources = new Set(session?.works.filter((work) => work.state === 'PENDING').map((work) => work.upstreamSource));

    return (session?.sources ?? []).filter((source) => source.state !== 'MATCHED' && pendingSources.has(source.upstreamId));
  });

  constructor() {
    void this.imports.load(this.kind);
  }

  protected pick(event: Event) {
    const input = event.target as HTMLInputElement;

    this.fileState.set(input.files?.[0] ?? null);
  }

  protected async start() {
    const file = this.fileState();

    if (file) {
      await this.imports.start(file);

      if (!this.imports.error()) this.fileState.set(null);
    }
  }

  protected async install(offer: MihonOffer) {
    const accepted = await this.confirmation.ask(
      {
        header: 'mihon.install.title',
        message: 'mihon.install.message',
        params: { name: offer.name, version: offer.version },
        accept: 'mihon.install.accept',
        reject: 'mihon.cancel',
      },
      this.destroyRef,
    );

    if (accepted && (await this.imports.install(offer.offerId))) {
      this.installedState.update((set) => new Set([...set, offer.offerId]));
    }
  }

  protected async confirm() {
    const accepted = await this.confirmation.ask(
      {
        header: 'mihon.confirm.title',
        message: this.kind === 'server' ? 'mihon.confirm.messageServer' : 'mihon.confirm.messagePersonal',
        accept: 'mihon.confirm.accept',
        reject: 'mihon.cancel',
      },
      this.destroyRef,
    );

    if (accepted) await this.imports.confirm();
  }

  protected async discard(analysisOnly = false) {
    const sessionId = this.imports.session()?.id;
    const reported = !analysisOnly && this.imports.step() === 'report';
    const accepted =
      reported ||
      (await this.confirmation.ask(
        {
          header: analysisOnly ? 'mihon.converting.cancel' : 'mihon.discard.title',
          message: 'mihon.discard.message',
          accept: 'mihon.discard.accept',
          reject: 'mihon.cancel',
          destructive: true,
        },
        this.destroyRef,
      ));

    if (accepted && this.imports.session()?.id === sessionId) await this.imports.discard(analysisOnly);
  }
}
