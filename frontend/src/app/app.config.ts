import { provideHttpClient, withInterceptors } from '@angular/common/http';
import type { ApplicationConfig } from '@angular/core';
import { provideRouter } from '@angular/router';
import { provideTranslateService } from '@ngx-translate/core';
import { ConfirmationService } from '@openng/optimus-ui/api';
import { provideOptimus } from '@openng/optimus-ui/config';
import Aura from '@openng/optimus-ui-themes/aura';
import { routes } from './app.routes.js';
import { authInterceptor } from './core/auth/auth.interceptor.js';

export const appConfig: ApplicationConfig = {
  providers: [
    provideHttpClient(withInterceptors([authInterceptor])),
    provideTranslateService({ fallbackLang: 'en-us' }),
    provideRouter(routes),
    // One confirmation dialog for the whole application; see shared/ui/confirmation.ts.
    ConfirmationService,
    provideOptimus({
      theme: {
        preset: Aura,
        options: {
          darkModeSelector: false,
          // Shares the `components` layer with application foundations; see src/styles.css.
          cssLayer: { name: 'components', order: 'theme, base, components, utilities' },
        },
      },
    }),
  ],
};
