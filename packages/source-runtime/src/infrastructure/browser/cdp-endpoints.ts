import { isIP } from 'node:net';
import { lookup } from 'node:dns/promises';
import { SourceError } from '@manga-happiness/extractor-sdk';

function privateAddress(address: string): boolean {
  if (address === '::1' || address.startsWith('fc') || address.startsWith('fd') || address.startsWith('fe80:')) {
    return true;
  }

  const parts = address.split('.').map(Number);

  return (
    parts.length === 4 &&
    (parts[0] === 127 ||
      parts[0] === 10 ||
      (parts[0] === 192 && parts[1] === 168) ||
      (parts[0] === 172 && parts[1]! >= 16 && parts[1]! <= 31))
  );
}

export async function assertPrivateCdpEndpoint(endpoint: string): Promise<void> {
  const url = new URL(endpoint);

  if (!['http:', 'https:', 'ws:', 'wss:'].includes(url.protocol)) {
    throw new SourceError('IDENTITY_CONFLICT', 'CDP must use a private HTTP/WebSocket endpoint');
  }

  const hostname = url.hostname.replace(/^\[|\]$/g, '');
  const addresses = isIP(hostname) ? [{ address: hostname }] : await lookup(hostname, { all: true });

  if (!addresses.length || addresses.some(({ address }) => !privateAddress(address))) {
    throw new SourceError('IDENTITY_CONFLICT', 'CDP endpoint must resolve exclusively to loopback/private addresses');
  }
}
