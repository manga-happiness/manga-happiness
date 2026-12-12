# Runner release signing key

The backend accepts a downloaded runner release only when `runner-release.json` carries an
Ed25519 signature that matches `public-key.pem` from this folder, copied into the image at
`/opt/manga/runner-release/public-key.pem`. Without that file the image still runs its bundled
runner, and release updates stay disabled.

Create the key pair once, outside the repository:

```sh
openssl genpkey -algorithm ed25519 -out runner-release-signing.pem
openssl pkey -in runner-release-signing.pem -pubout -out infra/runner-release/public-key.pem
```

Commit only `public-key.pem`. Store `runner-release-signing.pem` as the
`RUNNER_RELEASE_SIGNING_KEY` secret of the repository that publishes releases
(`.github/workflows/runner-release.yml`), and keep an offline copy. Rotating the key needs a new
image, because the public key is part of it.
