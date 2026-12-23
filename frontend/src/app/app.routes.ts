import { inject } from '@angular/core';
import { type RedirectFunction, Router, type Routes } from '@angular/router';
import { runnerCompatible, runnerIncompatible } from './core/runtime-status/runner-compatible.guard.js';
import { RUNTIME_INCOMPATIBLE_PATH } from './core/runtime-status/runner-compatibility.js';
import { anonymousOnly, authenticated, minimumRole, setupRequired } from './core/auth/auth.guards.js';
import { LOGIN_PATH, SETUP_PATH } from './core/auth/auth-session.js';

// Every screen is lazy loaded from its feature folder. Sign-in and the first-run setup never
// depend on the runner. Every other screen needs a session first; then a runner of another
// version is a critical failure that redirects to the blocking page until a compatible runner
// answers; then each feature declares the minimum role it needs. Guards of nested levels run in
// order, so authentication always comes before the runner check.
const reader = minimumRole('reader');
const curator = minimumRole('curator');
const admin = minimumRole('admin');
const sourcesSearch: RedirectFunction = ({ queryParams, fragment }) =>
  inject(Router).createUrlTree(['/sources', 'search'], fragment === null ? { queryParams } : { queryParams, fragment });

export const routes: Routes = [
  {
    path: SETUP_PATH,
    canActivate: [setupRequired],
    loadComponent: () => import('./features/auth/setup-page/setup-page.js').then((m) => m.SetupPage),
  },
  {
    path: LOGIN_PATH,
    canActivate: [anonymousOnly],
    loadComponent: () => import('./features/auth/login-page/login-page.js').then((m) => m.LoginPage),
  },
  {
    path: '',
    canActivateChild: [authenticated],
    children: [
      {
        path: RUNTIME_INCOMPATIBLE_PATH,
        canActivate: [runnerIncompatible],
        loadComponent: () =>
          import('./features/runtime-incompatible/runtime-incompatible-page/runtime-incompatible-page.js').then(
            (m) => m.RuntimeIncompatiblePage,
          ),
      },
      {
        path: '',
        canActivateChild: [runnerCompatible],
        children: [
          { path: '', pathMatch: 'full', redirectTo: 'my-library' },
          {
            path: 'my-library',
            canActivate: [reader],
            loadComponent: () => import('./features/library/library-page/library-page.js').then((m) => m.LibraryPage),
            data: { personal: true },
          },
          {
            path: 'my-library/mihon/import',
            canActivate: [reader],
            loadComponent: () => import('./features/mihon/mihon-import-page/mihon-import-page.js').then((m) => m.MihonImportPage),
            data: { kind: 'personal' },
          },
          {
            path: 'history',
            canActivate: [reader],
            loadComponent: () => import('./features/history/history-page/history-page.js').then((m) => m.HistoryPage),
          },
          {
            path: 'updates',
            canActivate: [reader],
            loadComponent: () => import('./features/updates/updates-page/updates-page.js').then((m) => m.UpdatesPage),
          },
          {
            path: 'my-library/mihon/export',
            canActivate: [reader],
            loadComponent: () => import('./features/mihon/mihon-export-page/mihon-export-page.js').then((m) => m.MihonExportPage),
          },
          {
            path: 'server-library/mihon/import',
            canActivate: [curator],
            loadComponent: () => import('./features/mihon/mihon-import-page/mihon-import-page.js').then((m) => m.MihonImportPage),
            data: { kind: 'server' },
          },
          {
            path: 'server-library',
            canActivate: [curator],
            loadComponent: () => import('./features/library/library-page/library-page.js').then((m) => m.LibraryPage),
          },
          {
            path: 'manga/:sourceId/:mangaId',
            canActivate: [reader],
            loadComponent: () => import('./features/library/manga-page/manga-page.js').then((m) => m.MangaPage),
          },
          {
            // Full-screen reader, rendered outside the shell chrome (see Shell).
            path: 'read/:sourceId/:mangaId/:chapterId',
            canActivate: [reader],
            loadComponent: () => import('./features/reader/reader-page/reader-page.js').then((m) => m.ReaderPage),
          },
          {
            path: 'preferences',
            canActivate: [reader],
            loadComponent: () => import('./features/preferences/preferences-page/preferences-page.js').then((m) => m.PreferencesPage),
          },
          {
            // Where a tracker authorization returns; it finishes the connection and goes back to Preferências.
            path: 'trackers/callback/:provider',
            canActivate: [reader],
            loadComponent: () => import('./features/preferences/tracker-callback/tracker-callback.js').then((m) => m.TrackerCallback),
          },
          {
            path: 'account',
            canActivate: [reader],
            loadComponent: () => import('./features/account/account-page/account-page.js').then((m) => m.AccountPage),
          },
          {
            path: 'sources/repositories',
            canActivate: [admin],
            loadComponent: () => import('./features/sources/sources-page/sources-page.js').then((m) => m.SourcesPage),
            data: { section: 'repositories' },
          },
          {
            path: 'sources/installed',
            canActivate: [curator],
            loadComponent: () => import('./features/sources/sources-page/sources-page.js').then((m) => m.SourcesPage),
            data: { section: 'installed' },
          },
          {
            path: 'sources/search',
            canActivate: [curator],
            loadComponent: () => import('./features/sources/sources-page/sources-page.js').then((m) => m.SourcesPage),
            data: { section: 'search' },
          },
          {
            path: 'sources',
            pathMatch: 'full',
            redirectTo: sourcesSearch,
          },
          {
            path: 'search',
            pathMatch: 'full',
            redirectTo: sourcesSearch,
          },
          {
            path: 'search/:sourceId/:mangaId',
            canActivate: [curator],
            loadComponent: () => import('./features/catalog/catalog-manga-page/catalog-manga-page.js').then((m) => m.CatalogMangaPage),
          },
          {
            path: 'downloads',
            canActivate: [curator],
            loadComponent: () => import('./features/downloads/downloads-page/downloads-page.js').then((m) => m.DownloadsPage),
          },
          {
            // The chapter import changes the library's downloads. The list of imports: the
            // server queue, the history and the caller's drafts, one tab each.
            path: 'import/chapters',
            canActivate: [curator],
            loadComponent: () => import('./features/imports/import-list-page/import-list-page.js').then((m) => m.ImportListPage),
          },
          {
            // One import: `new` for the upload of a new draft, then the draft's own ID.
            path: 'import/chapters/:id',
            canActivate: [curator],
            loadComponent: () => import('./features/imports/import-page/import-page.js').then((m) => m.ImportPage),
          },
          {
            path: 'my-categories',
            canActivate: [reader],
            loadComponent: () => import('./features/categories/categories-page/categories-page.js').then((m) => m.CategoriesPage),
            data: { personal: true },
          },
          {
            path: 'server-categories',
            canActivate: [curator],
            loadComponent: () => import('./features/categories/categories-page/categories-page.js').then((m) => m.CategoriesPage),
          },
          {
            path: 'settings',
            canActivate: [admin],
            loadComponent: () => import('./features/settings/settings-page/settings-page.js').then((m) => m.SettingsPage),
          },
          {
            // The restore wizard; the session lives on the server, so the page resumes at its step.
            path: 'restore',
            canActivate: [admin],
            loadComponent: () => import('./features/restore/restore-page/restore-page.js').then((m) => m.RestorePage),
          },
          {
            // Recent logs of the backend, runner and solver; read-only, administrators only.
            path: 'logs',
            canActivate: [admin],
            loadComponent: () => import('./features/logs/logs-page/logs-page.js').then((m) => m.LogsPage),
          },
          {
            path: 'users',
            canActivate: [admin],
            loadComponent: () => import('./features/users/users-page/users-page.js').then((m) => m.UsersPage),
          },
          {
            // Library works whose latest chapter check failed.
            path: 'library-update-errors',
            canActivate: [curator],
            loadComponent: () =>
              import('./features/library-update-errors/update-errors-page/update-errors-page.js').then((m) => m.UpdateErrorsPage),
          },
          {
            path: 'interventions',
            canActivate: [curator],
            loadComponent: () =>
              import('./features/interventions/interventions-page/interventions-page.js').then((m) => m.InterventionsPage),
          },
          {
            path: 'interventions/:id/browser',
            canActivate: [curator],
            loadComponent: () =>
              import('./features/interventions/intervention-desktop/intervention-desktop.js').then((m) => m.InterventionDesktop),
          },
          {
            path: 'interventions/:id',
            canActivate: [curator],
            loadComponent: () =>
              import('./features/interventions/interventions-page/interventions-page.js').then((m) => m.InterventionsPage),
          },
          { path: '**', redirectTo: 'my-library' },
        ],
      },
    ],
  },
];
