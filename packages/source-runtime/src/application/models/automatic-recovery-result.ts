/** `challenge`: whether the solver met a challenge; `false` means it saw the site without one. */
export type AutomaticRecoveryResult =
  { state: 'VALIDATION_REQUIRED'; challenge?: boolean } | { state: 'INTERVENTION_REQUIRED'; reason: string };
