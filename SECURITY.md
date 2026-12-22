# Security

## Which versions get fixes

Until 1.0, the newest release only. A fix comes as a new release; a published version is never replaced, and neither is a
published image tag: an image tag is never rebuilt, and `latest` moves to the new release (only a release that is not a
pre-release moves it).

## Reporting a vulnerability

Do not open a public issue. Use GitHub's private vulnerability reporting (the "Report a vulnerability" button under the
**Security** tab of this repository), or write to `info@generativearchitects.ai`.

Give the version, what you saw and how to reproduce it, with invented names: never send data or program names of a real system.
You get an answer within a few working days; a confirmed problem is fixed in a new release, and the release notes name it once
a fixed version exists.

## What is checked

Every week, every release is scanned as it was published: the archives from the GitHub Release and both platforms of the image
on Docker Hub, with [Grype](https://github.com/anchore/grype). The result is public, with the tool, the date of its database
and the digests of what was scanned: the run of the [security workflow](https://github.com/generativearchitects-ai/slay400/actions/workflows/security.yml),
its summary and its `security-report` file. The report keeps the gateway's own libraries apart from the base image (the
operating system and the Java runtime).

The report does not cover JT400 (JTOpen): no archive and no image contains it (it is the operator's); its own advisories are at
https://github.com/IBM/JTOpen/security/advisories.

Pull requests are scanned before they are merged, our code is analysed with CodeQL, and the project is measured by OpenSSF
Scorecard. A finding is set aside only in the open, in `.github/vulnerability-exceptions.json`: each exception has a reason
and an end date.

## Which image am I running?

The image carries the revision of the commit it was built from in the label `org.opencontainers.image.revision`, and its
version in `org.opencontainers.image.version`. Check them, and the digest, against the report:

```sh
docker image inspect --format '{{index .RepoDigests 0}}' generativearchitects/slay400:<version>
docker image inspect --format '{{index .Config.Labels "org.opencontainers.image.revision"}}' generativearchitects/slay400:<version>
```
