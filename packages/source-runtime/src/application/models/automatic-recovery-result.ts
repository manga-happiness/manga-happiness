export type AutomaticRecoveryResult = { state: 'VALIDATION_REQUIRED' } | { state: 'INTERVENTION_REQUIRED'; reason: string };
