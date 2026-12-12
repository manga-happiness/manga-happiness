import { DOCUMENT } from '@angular/common';
import { Injectable, inject, signal } from '@angular/core';
import type { DestroyRef } from '@angular/core';
import { ConfirmationService } from '@openng/optimus-ui/api';

/** Translation keys (and parameters) of one confirmation; text is translated while shown. */
export interface ConfirmationRequest {
  readonly header: string;
  readonly message: string;
  readonly params?: Readonly<Record<string, unknown>>;
  readonly accept: string;
  readonly reject: string;
  /** Marks the accept action as destructive (danger button and warning icon). */
  readonly destructive?: boolean;
}

/**
 * Opens the application's single Optimus confirmation dialog (`app-confirm-dialog`, in the shell)
 * and resolves whether the user accepted. Escape and the reject button resolve `false`; opening
 * another confirmation or destroying the owner rejects the pending one. On close, focus returns
 * to the element that opened it.
 */
@Injectable({ providedIn: 'root' })
export class Confirmation {
  private readonly confirmations = inject(ConfirmationService);
  private readonly document = inject(DOCUMENT);
  private readonly requestState = signal<ConfirmationRequest | null>(null);
  readonly request = this.requestState.asReadonly();
  private settle: ((accepted: boolean) => void) | undefined;

  ask(request: ConfirmationRequest, owner: DestroyRef): Promise<boolean> {
    this.settle?.(false);
    const opener = this.document.activeElement as HTMLElement | null;

    this.requestState.set(request);

    return new Promise<boolean>((resolve) => {
      const done = (accepted: boolean) => {
        if (this.settle !== done) {
          return;
        }

        this.settle = undefined;
        stopOwner();

        if (opener?.isConnected && typeof opener.focus === 'function') {
          setTimeout(() => opener.focus());
        }

        resolve(accepted);
      };
      const stopOwner = owner.onDestroy(() => {
        if (this.settle !== done) {
          return;
        }

        this.confirmations.close();
        done(false);
      });

      this.settle = done;
      this.confirmations.confirm({
        accept: () => done(true),
        reject: () => done(false),
        acceptButtonProps: request.destructive ? { severity: 'danger' } : {},
        rejectButtonProps: { severity: 'secondary', outlined: true },
      });
    });
  }
}
