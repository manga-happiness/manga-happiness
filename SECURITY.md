# Security policy

## Reporting a vulnerability

Please report vulnerabilities privately through GitHub: open the repository's **Security** tab and choose **Report a vulnerability**. Do not open a public issue, and do not include real credentials, session cookies or personal data in the report.

Include what is affected, how to reproduce it and the impact you see. You will get an answer as soon as possible; once a fix is released, the advisory is published with credit, unless you prefer otherwise.

## Supported versions

Fixes go to the latest release and to the `edge` image built from `master`.

## Scope

Sources installed from third-party repositories run code on your server by design (see [sources](docs/sources.md)); problems inside a source belong to its repository. Reports about the isolation between sources and the server are in scope.
