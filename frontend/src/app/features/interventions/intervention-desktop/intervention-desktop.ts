import { DOCUMENT } from '@angular/common';
import { Component, DestroyRef, ElementRef, afterNextRender, computed, inject, signal, viewChild } from '@angular/core';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { combineLatest } from 'rxjs';
import type { Subscription } from 'rxjs';
import { applicationSocketUrl } from '../../../core/api/application-url.js';
import { AuthSession } from '../../../core/auth/auth-session.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { interventionEndText } from '../../../shared/presentation/intervention-end.js';
import { NoVncDesktop } from './novnc-desktop.js';

/**
 * Authorized intervention desktop. Every identity/ticket pair opens a new connection after the
 * previous one is closed; an authorization is never reused for another intervention. The ticket
 * is removed from the visible URL immediately.
 */
@Component({
  selector: 'app-intervention-desktop',
  imports: [TranslatePipe, RouterLink],
  templateUrl: './intervention-desktop.html',
  styleUrl: './intervention-desktop.scss',
})
export class InterventionDesktop {
  private readonly route = inject(ActivatedRoute);
  private readonly document = inject(DOCUMENT);
  private readonly screen = viewChild.required<ElementRef<HTMLElement>>('screen');
  protected readonly id = signal(this.route.snapshot.paramMap.get('id') ?? '');
  protected readonly status = signal('browser.connecting');
  private readonly runtime = inject(RuntimeStatus);
  /** Why the verification ended, once the runner says so; the desktop then explains it. */
  protected readonly endReason = computed(
    () => this.runtime.snapshot().interventions.find((item) => item.id === this.id())?.endReason ?? null,
  );
  protected readonly endText = interventionEndText;
  private desktop: NoVncDesktop | undefined;
  private subscription: Subscription | undefined;

  constructor() {
    afterNextRender(() => {
      this.subscription = combineLatest([this.route.paramMap, this.route.queryParamMap]).subscribe(([params, query]) =>
        this.connect(params.get('id') ?? '', query.get('ticket')),
      );
    });
    // The desktop closes as soon as the session ends, before the login screen replaces it.
    const stop = inject(AuthSession).onSessionEnd(() => this.close());

    inject(DestroyRef).onDestroy(() => {
      stop();
      this.subscription?.unsubscribe();
      this.close();
    });
  }

  private connect(id: string, ticket: string | null) {
    this.close();
    this.id.set(id);
    this.status.set('browser.connecting');
    const location = this.document.location;

    this.document.defaultView?.history.replaceState(null, '', location.pathname);

    if (!ticket || !/^[A-Za-z0-9_-]{48}$/.test(ticket)) {
      this.status.set('browser.expired');

      return;
    }

    const url = applicationSocketUrl(
      `api/interventions/${encodeURIComponent(id)}/desktop?ticket=${encodeURIComponent(ticket)}`,
      this.document.baseURI,
    );

    this.desktop = new NoVncDesktop(this.screen().nativeElement, url, {
      connected: () => this.status.set('browser.connected'),
      ended: () => this.status.set('browser.ended'),
      unavailable: () => this.status.set('browser.unavailable'),
    });
  }

  private close() {
    this.desktop?.dispose();
    this.desktop = undefined;
  }
}
