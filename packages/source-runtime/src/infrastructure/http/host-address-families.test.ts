import type { networkInterfaces } from 'node:os';
import { describe, expect, it } from 'vitest';
import { hostAddressFamilies } from './host-address-families.js';

const address = (value: string, internal = false) => ({
  address: value,
  internal,
  netmask: '',
  mac: '',
  cidr: null,
  ...(value.includes(':') ? { family: 'IPv6' as const, scopeid: 0 } : { family: 'IPv4' as const }),
});
const families = (...addresses: ReturnType<typeof address>[]) =>
  hostAddressFamilies({ lo: [address('127.0.0.1', true), address('::1', true)], eth0: addresses } as ReturnType<typeof networkInterfaces>);

describe('IP families of the host', () => {
  it('lists only the families with an address that can reach a site', () => {
    expect(families(address('192.168.0.2'), address('2001:db8::2'))).toEqual([4, 6]);
    expect(families(address('172.18.0.3'), address('fe80::1'))).toEqual([4]);
    expect(families(address('169.254.10.1'), address('2001:db8::2'))).toEqual([6]);
    expect(families()).toEqual([]);
  });
});
