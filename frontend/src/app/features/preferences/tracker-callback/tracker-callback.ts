import { Component, DestroyRef, inject, signal } from '@angular/core';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { errorMessage } from '../../../core/api/api-errors.js';
import { TrackersApi } from '../../../core/api/trackers-api.js';

/**
 * The page a tracker's authorization returns to (`/trackers/callback/:provider`). The session
 * cookie is not sent on that cross-site arrival, so this page finishes the authorization with a
 * same-site request that carries it, then returns to the Rastreadores tab. A refusal or an
 * expired authorization stays here with a way back.
 */
@Component({
  selector: 'app-tracker-callback',
  imports: [RouterLink, TranslatePipe],
  templateUrl: './tracker-callback.html',
  styleUrl: './tracker-callback.scss',
})
export class TrackerCallback {
  private readonly api = inject(TrackersApi);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  protected readonly error = signal('');
  private alive = true;

  constructor() {
    inject(DestroyRef).onDestroy(() => (this.alive = false));
    void this.finish();
  }

  private async finish() {
    const provider = this.route.snapshot.paramMap.get('provider') ?? '';
    const query = this.route.snapshot.queryParamMap;
    const code = query.get('code');
    const state = query.get('state');

    if (query.get('error') || !code || !state) {
      this.error.set('trackers.callback.denied');

      return;
    }

    try {
      await this.api.complete(provider, code, state);

      if (this.alive) {
        await this.router.navigate(['/preferences'], { queryParams: { page: 'trackers', connected: provider }, replaceUrl: true });
      }
    } catch (error) {
      if (this.alive) {
        this.error.set(errorMessage(error));
      }
    }
  }
}
