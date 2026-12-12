package app.mangahappiness.infrastructure.security

/** A stored secret was not sealed by the configured key for its row; carries no secret material. */
class SecretDecryptionException : RuntimeException("A stored secret could not be decrypted with the configured key")
