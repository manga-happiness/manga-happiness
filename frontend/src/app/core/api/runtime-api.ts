import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type {
  ChallengeSolverSettings,
  Identity,
  InterventionAccess,
  RuntimeCompatibility,
  Session,
  Snapshot,
  SourcePageDelivery,
} from './runtime.models.js';
import { request, segment } from './http-request.js';

/** Public runtime status, session identity and authorized intervention access. */
@Injectable({ providedIn: 'root' })
export class RuntimeApi {
  private readonly http = inject(HttpClient);

  runtime() {
    return request(this.http.get<Snapshot>('api/runtime'));
  }

  events() {
    return new EventSource('api/events');
  }

  compatibility() {
    return request(this.http.get<RuntimeCompatibility>('api/runtime/compatibility'));
  }

  challengeSolver() {
    return request(this.http.get<ChallengeSolverSettings>('api/settings/challenge-solver'));
  }

  saveChallengeSolver(value: ChallengeSolverSettings) {
    return request(this.http.put<ChallengeSolverSettings>('api/settings/challenge-solver', value));
  }

  pageDelivery(sourceId: string) {
    return request(this.http.get<SourcePageDelivery>(`api/sources/${segment(sourceId)}/page-delivery`));
  }

  savePageDelivery(sourceId: string, allowed: boolean) {
    return request(this.http.put<SourcePageDelivery>(`api/sources/${segment(sourceId)}/page-delivery`, { allowed }));
  }

  identity(session: Session, identity: Identity) {
    return request(
      this.http.put<Session>(`api/sessions/${segment(session.id)}/identity`, {
        expectedGeneration: session.generation,
        identity,
      }),
    );
  }

  access(interventionId: string) {
    return request(this.http.post<InterventionAccess>(`api/interventions/${segment(interventionId)}/access`, {}));
  }

  cancelIntervention(id: string) {
    return request(this.http.post<void>(`api/interventions/${segment(id)}/cancel`, {}));
  }

  clearInterventionHistory() {
    return request(this.http.delete<void>('api/interventions/history'));
  }
}
