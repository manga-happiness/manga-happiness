import { LucideShieldAlert } from '@lucide/angular';
import { DOCUMENT } from '@angular/common';
import { Component, DestroyRef, computed, effect, inject, input, output, signal, untracked } from '@angular/core';
import { RouterLink } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { ReaderApi } from '../../../core/api/reader-api.js';
import type { ReaderVerification } from '../../../core/api/reader.models.js';
import { Language } from '../../../core/localization/language.js';
import { interventionEndText } from '../../../shared/presentation/intervention-end.js';
import { TERMINAL_VERIFICATION_STATES, VerificationPolling, remainingMinutes } from '../data-access/verification-polling.js';

export type VerificationView = 'checking' | 'waiting' | 'resolved' | 'ended';

/** What the notice says for a runner state. */
export function verificationView(state: string | undefined): VerificationView {
  if (state === 'RESOLVED') {
    return 'resolved';
  }

  if (state && TERMINAL_VERIFICATION_STATES.has(state)) {
    return 'ended';
  }

  return state === 'AUTO_SOLVING' || state === 'VALIDATING' ? 'checking' : 'waiting';
}

/**
 * A human verification met while reading online. Readers are asked to have a curator or an
 * administrator complete it before it expires; curators and administrators also get the link to
 * it. The state is read every few seconds only while the notice is shown and the page is visible;
 * a resolved verification continues the reading by itself, and an ended one offers only a manual
 * new attempt.
 */
@Component({
  selector: 'app-verification-notice',
  imports: [LucideShieldAlert, RouterLink, TranslatePipe],
  templateUrl: './verification-notice.html',
  styleUrl: './verification-notice.scss',
})
export class VerificationNotice {
  private readonly api = inject(ReaderApi);
  private readonly document = inject(DOCUMENT);
  private readonly language = inject(Language);
  readonly verification = input<ReaderVerification | null>(null);
  /** Curators and administrators may open the verification. */
  readonly canResolve = input(false);
  readonly resolved = output<void>();
  readonly retry = output<void>();
  private readonly currentState = signal<ReaderVerification | null>(null);
  private readonly now = signal(Date.now());
  protected readonly current = computed(() => this.currentState() ?? this.verification());
  protected readonly view = computed(() => verificationView(this.current()?.state));
  protected readonly endText = interventionEndText;
  protected readonly minutes = computed(() => remainingMinutes(this.current()?.expiresAt, this.now()));
  protected readonly expiry = computed(() => {
    const expiresAt = this.current()?.expiresAt;

    return expiresAt
      ? new Intl.DateTimeFormat(this.language.locale(), { hour: '2-digit', minute: '2-digit' }).format(new Date(expiresAt))
      : null;
  });
  private readonly polling = new VerificationPolling({
    read: (id, signal) => this.api.verification(id, signal),
    onChange: (value) => this.update(value),
    visible: () => this.document.visibilityState !== 'hidden',
  });

  constructor() {
    const clock = setInterval(() => this.now.set(Date.now()), 15_000);
    const visibility = () => {
      if (this.document.visibilityState !== 'hidden') {
        this.polling.wake();
      }
    };

    this.document.addEventListener('visibilitychange', visibility);
    inject(DestroyRef).onDestroy(() => {
      clearInterval(clock);
      this.document.removeEventListener('visibilitychange', visibility);
      this.polling.stop();
    });
    effect(() => {
      const value = this.verification();

      untracked(() => {
        this.currentState.set(null);

        if (value && !TERMINAL_VERIFICATION_STATES.has(value.state)) {
          this.polling.start(value.verificationId);
        } else {
          this.polling.stop();
        }
      });
    });
  }

  /** Applies a state read from the server; resolution continues the pending request. */
  update(value: ReaderVerification) {
    this.currentState.set(value);

    if (value.state === 'RESOLVED') {
      this.resolved.emit();
    }
  }

  protected tryAgain() {
    this.retry.emit();
  }
}
