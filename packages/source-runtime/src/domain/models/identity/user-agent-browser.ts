/** The browser engine a User-Agent claims, as far as the network client and client hints need it. */
export interface UserAgentBrowser {
  family: 'chrome' | 'firefox';
  /** Major version of the engine: Chromium for the Chrome family, Firefox otherwise. */
  major: number;
}
