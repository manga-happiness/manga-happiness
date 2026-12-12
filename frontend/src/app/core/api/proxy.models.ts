export const proxyCategories = ['SOURCES', 'WEBHOOKS', 'TRACKERS', 'REPOSITORIES', 'RUNNER_RELEASES'] as const;

export type ProxyCategory = (typeof proxyCategories)[number];
export type SourceProxyMode = 'INHERIT' | 'OVERRIDE' | 'DISABLED';

export interface ProxyCredential {
  username: string;
  password: string;
  remove: boolean;
}

export interface ProxyEndpointDraft {
  address: string;
  credential: ProxyCredential;
}

export interface ProxyEntry {
  id: string;
  name: string;
  enabled: boolean;
  address: string;
  allCategories: boolean;
  categories: ProxyCategory[];
  hasCredential: boolean;
  credentialMissing: boolean;
  unused: boolean;
}

export interface ProxyList {
  listRevision: string;
  proxies: ProxyEntry[];
  effective: Record<ProxyCategory, string | null>;
}

export interface ProxyEntryEdit extends ProxyEndpointDraft {
  id?: string;
  name: string;
  enabled: boolean;
  allCategories: boolean;
  categories: ProxyCategory[];
}

export interface SourceProxy {
  revision: string | null;
  mode: SourceProxyMode;
  address: string | null;
  hasCredential: boolean;
  credentialMissing: boolean;
  inheritedProxyName: string | null;
}

export interface ProxyTestResult {
  status: 'OK' | 'PROXY_UNREACHABLE' | 'PROXY_AUTH_REJECTED' | 'TUNNEL_REFUSED' | 'TLS_ERROR' | 'TIMEOUT';
  latencyMs?: number;
}

export function emptyProxyCredential(): ProxyCredential {
  return { username: '', password: '', remove: false };
}

export function testProxyEndpoint({ address, credential }: ProxyEndpointDraft) {
  const parsed = /^http:\/\/(?:\[([^\]]+)\]|([^@:/?#\s]+)):(\d+)$/i.exec(address.trim());

  if (!parsed) return;
  const host = parsed[1] ?? parsed[2]!;
  const port = Number(parsed[3]);

  if (!Number.isInteger(port) || port < 1 || port > 65535) return;

  return { host, port, ...credential };
}
