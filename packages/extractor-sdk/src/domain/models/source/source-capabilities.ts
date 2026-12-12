export interface SourceCapabilities {
  popular: boolean;
  latestUpdates: boolean;
  filters: boolean;
  dynamicFilters: boolean;
  preferences: boolean;
  browserVerification: boolean;
  imageUrlResolution: boolean;
  upstreamIdentity?: 'offline' | 'online';
}
