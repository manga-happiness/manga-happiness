export interface SourceCapabilities {
  popular: boolean;
  latestUpdates: boolean;
  filters: boolean;
  dynamicFilters: boolean;
  preferences: boolean;
  browserVerification: boolean;
  imageUrlResolution: boolean;
  upstreamIdentity?: 'offline' | 'online';
  /**
   * The source runs automatic browser tasks (`BrowserCapability.run`, since SDK 1.2.0). Declaring it
   * requires a `minimumSdk` of at least `1.2.0`; hosts offer `run` only to sources that declare it.
   */
  browserAutomation?: boolean;
}
