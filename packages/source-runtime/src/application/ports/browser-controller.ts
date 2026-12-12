import type { RuntimeBrowser } from './runtime-browser.js';
import type { BrowserOpening } from '../models/browser-opening.js';
import type { RuntimeSession } from '../../domain/models/session/runtime-session.js';

/** Opens the browser bound to a session for human or automated recovery. */
export interface BrowserController {
  open(session: RuntimeSession, signal?: AbortSignal, opening?: BrowserOpening): Promise<RuntimeBrowser>;
}
