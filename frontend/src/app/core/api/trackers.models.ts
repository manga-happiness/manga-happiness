// Public tracker contracts of the Kotlin application API. Credentials never appear here: a
// connection carries only its status and the external account's metadata.

export type TrackerAuth = 'oauth' | 'password';
export type TrackerConnectionState = 'connected' | 'expired';
/** How often a connection synchronizes every linked work of the personal library. */
export type TrackerLibrarySync = 'off' | 'every-12-hours' | 'every-24-hours';
export const TRACKER_LIBRARY_SYNCS: readonly TrackerLibrarySync[] = ['off', 'every-12-hours', 'every-24-hours'];

export interface TrackerProvider {
  id: string;
  name: string;
  auth: TrackerAuth;
  /** False when this server has no client registered for the provider. */
  available: boolean;
}

export interface TrackerConnection {
  id: string;
  provider: string;
  accountName: string;
  state: TrackerConnectionState;
  sendOnRead: boolean;
  syncOnOpen: boolean;
  librarySync: TrackerLibrarySync;
  /** When the last periodic library synchronization started, or null when none ran. */
  librarySyncedAt: number | null;
  createdAt: number;
  updatedAt: number;
}

export interface Trackers {
  providers: TrackerProvider[];
  connections: TrackerConnection[];
}

/** A provider client as administrators see it: the client id, and only whether a secret is set. */
export interface TrackerClient {
  provider: string;
  name: string;
  clientId: string | null;
  secretSet: boolean;
  /** False for a provider that needs nothing on the server (Kitsu). */
  required: boolean;
}

/** The clients and the public address this server is configured with. */
export interface TrackerClients {
  publicUrl: string | null;
  clients: TrackerClient[];
}

export interface TrackerTest {
  result: 'valid' | 'invalid' | 'unavailable';
  accountName: string | null;
}

/** One link of a work through one of the user's connections, with that connection's state and triggers. */
export interface TrackerLink {
  connectionId: string;
  provider: string;
  accountName: string;
  connectionState: TrackerConnectionState;
  sendOnRead: boolean;
  syncOnOpen: boolean;
  remoteId: string;
  title: string;
  url: string | null;
  chapters: number | null;
  remoteProgress: number | null;
  lastSyncAt: number | null;
  lastError: string | null;
  /** A send after reading is still waiting to be delivered. */
  pending: boolean;
}

export type TrackerListStatus = 'reading' | 'completed' | 'on_hold' | 'dropped' | 'planned' | 'rereading';

/** The linked work in the account's list; dates are `yyyy-MM-dd` and a null score means none. */
export interface TrackerEntry {
  status: TrackerListStatus;
  chaptersRead: number;
  score: number | null;
  startDate: string | null;
  finishDate: string | null;
  totalChapters: number | null;
}

/** What one synchronization on open did for one connection. */
export interface TrackerSyncResult {
  connectionId: string;
  outcome: 'sent' | 'imported' | 'unchanged' | 'ambiguous' | 'failed';
  remoteProgress: number | null;
  markedRead: number;
  error: string | null;
}

/** One search result, with editorial content as the provider gave it. */
export interface TrackerWork {
  remoteId: string;
  title: string;
  alternativeTitles: string[];
  format: string | null;
  year: number | null;
  chapters: number | null;
  volumes: number | null;
  coverUrl: string | null;
  url: string | null;
}
