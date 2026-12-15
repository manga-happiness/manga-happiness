import { networkInterfaces } from 'node:os';
import type { AddressFamily } from '../../domain/models/session/address-family.js';

const LINK_LOCAL = /^(?:169\.254\.|fe[89ab][0-9a-f]:)/i;

/** The IP families this host has an address of, other than loopback and link-local ones, which reach no site. */
export function hostAddressFamilies(interfaces: ReturnType<typeof networkInterfaces> = networkInterfaces()): AddressFamily[] {
  const addresses = Object.values(interfaces)
    .flatMap((entries) => entries ?? [])
    .filter((entry) => !entry.internal && !LINK_LOCAL.test(entry.address));

  return ([4, 6] as const).filter((family) => addresses.some((entry) => entry.family === `IPv${family}`));
}
