export interface BrowserIdentityBinding {
  invalidate(sessionId: string): Promise<void>;
}
