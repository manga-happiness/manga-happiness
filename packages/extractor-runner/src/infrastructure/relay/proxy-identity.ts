import type { NetworkProxy, SolverIdentity } from '@manga-happiness/runtime-protocol';
import type { SessionIdentity } from '@manga-happiness/extractor-sdk';

export function prepareSolverIdentity(identity: SessionIdentity): SolverIdentity {
  const { proxy, ...fields } = identity;

  if (!proxy) return fields;
  const url = new URL(proxy);

  return {
    ...fields,
    proxy: {
      host: url.hostname.replace(/^\[(.*)\]$/, '$1'),
      port: Number(url.port || 80),
      ...(url.username ? { username: decodeURIComponent(url.username), password: decodeURIComponent(url.password) } : {}),
    },
  };
}

export function proxyUrl(proxy: NetworkProxy): string {
  const host = proxy.host.includes(':') ? `[${proxy.host}]` : proxy.host;
  const url = new URL(`http://${host}:${proxy.port}`);

  if (proxy.username !== undefined) url.username = encodeURIComponent(proxy.username);
  if (proxy.password !== undefined) url.password = encodeURIComponent(proxy.password);

  return url.href;
}

export function runtimeIdentity(identity: SolverIdentity): SessionIdentity {
  const { proxy, ...fields } = identity;

  return { ...fields, ...(proxy ? { proxy: proxyUrl(proxy) } : {}) };
}
