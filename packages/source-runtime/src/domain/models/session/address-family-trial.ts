import type { AddressFamily } from './address-family.js';
import type { RuntimeSession } from './runtime-session.js';

/**
 * Moves a session between the IP families of the host while a site refuses its challenge cookies. Those cookies only
 * work from the address that obtained them, and FlareSolverr or the challenge browser may have reached the site over
 * IPv4 while the source requests leave over IPv6, or the opposite. A proxied session leaves by its proxy, and a host
 * with a single family has nothing else to try.
 */
export class AddressFamilyTrial {
  private readonly families: (AddressFamily | undefined)[];
  private position = 0;

  constructor(
    private readonly session: RuntimeSession,
    available: readonly AddressFamily[],
  ) {
    const current = session.addressFamily;

    this.families =
      session.identity.proxy || available.length < 2 ? [current] : [current, ...available.filter((family) => family !== current)];
  }

  /** Moves to the next family. False once all were tried, with the session back on the one it started with. */
  next(): boolean {
    if (this.families.length === 1) {
      return false;
    }

    this.position = (this.position + 1) % this.families.length;
    this.session.addressFamily = this.families[this.position];

    return this.position !== 0;
  }

  /** Returns the session to the family it started with, unless it never left it. */
  reset(): void {
    if (this.position !== 0) {
      this.position = 0;
      this.session.addressFamily = this.families[0];
    }
  }
}
