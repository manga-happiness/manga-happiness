import type { RuntimeBrowser } from './runtime-browser.js';
import type { BrowserOpening } from '../models/browser-opening.js';
import type { AutomaticBrowserOpening } from '../models/automatic-browser-opening.js';
import type { RuntimeSession } from '../../domain/models/session/runtime-session.js';

/** Opens the browser bound to a session for human or automated recovery. */
export interface BrowserController {
  /** False when this host cannot provide a browser someone can interact with. */
  readonly humanAvailable?: boolean;
  open(session: RuntimeSession, signal?: AbortSignal, opening?: BrowserOpening): Promise<RuntimeBrowser>;
  /**
   * Opens a browser for an automatic task of [session]'s source (since 1.2.0): nobody drives it and it
   * belongs to no verification. It starts with the session's User-Agent, cookies and network route and
   * never hands its cookies back. A controller without it cannot run automatic tasks.
   */
  openAutomatic?(session: RuntimeSession, signal?: AbortSignal, opening?: AutomaticBrowserOpening): Promise<RuntimeBrowser>;
  /**
   * Whether [openAutomatic] waits for its own browser slot (a relayed browser waits in the backend's
   * solver queue); otherwise the recovery admits automatic tasks one at a time itself.
   */
  readonly queuesAutomatic?: boolean;
}
