export interface SessionIdentity {
  userAgent: string;
  proxy?: string;
  policy: 'fixed' | 'allow-joint-update';
}
