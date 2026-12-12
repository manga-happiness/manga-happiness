export type SourceCompatibility = { compatible: true } | { compatible: false; errorCode: 'INCOMPATIBLE_SOURCE_CONTRACT'; contract: string };
