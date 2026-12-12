import { HttpErrorResponse } from '@angular/common/http';
import type { HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { catchError, throwError } from 'rxjs';
import { AUTH_STATUS_CHECK } from '../api/auth-api.js';
import { AuthSession } from './auth-session.js';

function code(error: HttpErrorResponse): string | undefined {
  const body: unknown = error.error;

  return body && typeof body === 'object' && 'code' in body && typeof body.code === 'string' ? body.code : undefined;
}

/**
 * Rechecks the session on `UNAUTHENTICATED` or `SETUP_REQUIRED` and refreshes the role on
 * `FORBIDDEN`. The original error still reaches the caller, including sign-in failures.
 */
export const authInterceptor: HttpInterceptorFn = (request, next) => {
  if (request.context.get(AUTH_STATUS_CHECK)) {
    return next(request);
  }

  const auth = inject(AuthSession);

  return next(request).pipe(
    catchError((error: unknown) => {
      if (error instanceof HttpErrorResponse && request.url.startsWith('api/')) {
        const failure = code(error);

        if (error.status === 401 && failure === 'UNAUTHENTICATED') {
          void auth.expire();
        } else if (error.status === 409 && failure === 'SETUP_REQUIRED') {
          void auth.requireSetup();
        } else if (error.status === 403 && failure === 'FORBIDDEN') {
          void auth.refresh();
        }
      }

      return throwError(() => error);
    }),
  );
};
