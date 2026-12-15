import RFB from '@novnc/novnc';

export interface DesktopEvents {
  connected(): void;
  ended(): void;
  unavailable(): void;
}

/**
 * Imperative noVNC integration isolated from the Angular template. The owner creates one
 * connection per authorized ticket and disposes it before connecting again; events of a disposed
 * connection are ignored and its canvas is removed.
 */
export class NoVncDesktop {
  private readonly rfb: RFB;
  private disposed = false;

  constructor(
    private readonly screen: HTMLElement,
    url: string,
    events: DesktopEvents,
  ) {
    this.rfb = new RFB(screen, url, { shared: false });
    this.rfb.scaleViewport = true;
    this.rfb.resizeSession = false;
    this.rfb.viewOnly = false;
    this.rfb.background = '#1e2b22';
    const on = (name: string, listener: () => void) =>
      this.rfb.addEventListener(name, () => {
        if (!this.disposed) {
          listener();
        }
      });

    let connected = false;

    on('connect', () => {
      connected = true;
      events.connected();
    });
    on('disconnect', () => {
      if (connected) {
        events.ended();
      } else {
        events.unavailable();
      }

      this.screen.replaceChildren();
    });
    on('securityfailure', () => {
      events.unavailable();
      this.rfb.disconnect();
    });
  }

  dispose() {
    if (this.disposed) {
      return;
    }

    this.disposed = true;
    this.rfb.disconnect();
    this.screen.replaceChildren();
  }
}
