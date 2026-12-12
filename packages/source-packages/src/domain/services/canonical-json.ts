/** Deterministic JSON with object keys sorted, used for identities and fingerprints. */
export const canonicalJson = (value: unknown): string => {
  if (Array.isArray(value)) {
    return '[' + value.map(canonicalJson).join(',') + ']';
  }

  if (value !== null && typeof value === 'object') {
    return (
      '{' +
      Object.entries(value)
        .sort(([a], [b]) => a.localeCompare(b, 'en'))
        .map(([key, child]) => JSON.stringify(key) + ':' + canonicalJson(child))
        .join(',') +
      '}'
    );
  }

  return JSON.stringify(value);
};
