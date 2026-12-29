<p align="center">
  <img src="docs/assets/slay400-banner.svg" alt="slay400. RPG slay: turn your IBM i programs into REST, async and AI-ready APIs." width="100%">
</p>

# slay400

[![security](https://github.com/generativearchitects-ai/slay400/actions/workflows/security.yml/badge.svg?branch=main)](https://github.com/generativearchitects-ai/slay400/actions/workflows/security.yml)
[![CodeQL](https://github.com/generativearchitects-ai/slay400/actions/workflows/codeql.yml/badge.svg?branch=main)](https://github.com/generativearchitects-ai/slay400/actions/workflows/codeql.yml)
[![OpenSSF Scorecard](https://api.scorecard.dev/projects/github.com/generativearchitects-ai/slay400/badge)](https://scorecard.dev/viewer/?uri=github.com/generativearchitects-ai/slay400)

slay400 turns RPG programs on IBM i (AS/400) into managed, AI-ready APIs, generated from the PCML the compiler already produces.

This repository holds the gateway runtime, Community Edition: it interprets the `descriptor.json` of a bundle built by [slay400-core](https://github.com/generativearchitects-ai/slay400-core) and serves the generated APIs.

**Status: alpha.** Releases are on [GitHub](https://github.com/generativearchitects-ai/slay400/releases), as archives, and the container image is on [Docker Hub](https://hub.docker.com/r/generativearchitects/slay400) as `generativearchitects/slay400`. Interfaces and configuration can still change between versions.

Every release, archives and image, is scanned for known vulnerabilities every week; see [SECURITY.md](SECURITY.md) for the reports and how to report a problem.

## Run it

Install the latest release into `~/.slay400-gateway` (on Windows, `install.ps1`); it needs Java 21 or later:

```
curl -fsSL https://raw.githubusercontent.com/generativearchitects-ai/slay400/main/install.sh | sh
export PATH="$HOME/.slay400-gateway/bin:$PATH"
```

```
slay400-gateway run --config config.yaml      # start; --config config.yaml alone does the same
slay400-gateway check --config config.yaml    # check the configuration and the bundles as a start does, then exit
slay400-gateway --version
slay400-gateway help
```

`check` opens no connection to an IBM i. The launcher gives the JVM `-XX:+ExitOnOutOfMemoryError`, then `JAVA_OPTS`, then
`SLAY400_GATEWAY_OPTS`: both add options, and of two settings of one option the later wins, so `-XX:-ExitOnOutOfMemoryError` in
either turns that off. The container image adds `-Djava.io.tmpdir=/tmp` in the same way, before yours. Exit codes: 0, 1 when the
start or the check finds an error, 2 for a usage error, 70 when no Java 21 or later is found, 143 after `SIGTERM`.

Windows has no `SIGTERM`: Ctrl+C in the console stops the gateway in the same orderly way (the Java process exits with
130). Ending the process (`taskkill /F`, `Stop-Process`, the Task Manager) ends it at once: requests in flight are cut and
no `stopping` or `stopped` line is written.

`./mvnw verify` builds and tests it. The build is tested on Linux, Windows and macOS, and a clone needs no Git setting.

The build writes the same distribution as `gateway-server/target/slay400-gateway-<version>.tar.gz` and `.zip`: one folder
with `bin/` (the launchers), `lib/` (the gateway, `lib/ibmi/` the ibmi backend, `lib/ext/` empty, for JTOpen), `LICENSE`,
`THIRD-PARTY-NOTICES.md`, `bom.json` and `VERSION`.

## Documentation

The documentation is in [`docs/`](https://github.com/generativearchitects-ai/slay400/blob/main/docs), with every command and output taken from an example that the build runs:

- [Serve with a mock](https://github.com/generativearchitects-ai/slay400/blob/main/docs/get-started/serve-with-a-mock/index.md): the quickstart's bundle, served and called, without an IBM i.
- [Call a program on IBM i](https://github.com/generativearchitects-ai/slay400/blob/main/docs/tutorials/call-a-program-on-ibm-i/index.md) and [Publish a new version](https://github.com/generativearchitects-ai/slay400/blob/main/docs/tutorials/publish-a-new-version/index.md).
- Guides: [Tenants and environments](https://github.com/generativearchitects-ai/slay400/blob/main/docs/guides/tenants-and-environments/index.md), [Credentials](https://github.com/generativearchitects-ai/slay400/blob/main/docs/guides/credentials/index.md),
  [TLS and metrics](https://github.com/generativearchitects-ai/slay400/blob/main/docs/guides/tls-and-metrics/index.md), [Run in a container](https://github.com/generativearchitects-ai/slay400/blob/main/docs/guides/run-in-a-container/index.md).
- Reference: [configuration](https://github.com/generativearchitects-ai/slay400/blob/main/docs/reference/configuration/index.md), [URLs and routes](https://github.com/generativearchitects-ai/slay400/blob/main/docs/reference/urls-and-routes/index.md),
  [errors](https://github.com/generativearchitects-ai/slay400/blob/main/docs/reference/errors/index.md), [logs](https://github.com/generativearchitects-ai/slay400/blob/main/docs/reference/logs/index.md), [metrics](https://github.com/generativearchitects-ai/slay400/blob/main/docs/reference/metrics/index.md).
- Concepts: [How a call works](https://github.com/generativearchitects-ai/slay400/blob/main/docs/concepts/how-a-call-works/index.md).

## Metrics

The management listener serves `/metrics` in the Prometheus text format 0.0.4, also while the gateway is not ready; the API
listener never does. Labels come from the configuration and the bundles, never from a request. The
[metrics reference](https://github.com/generativearchitects-ai/slay400/blob/main/docs/reference/metrics/index.md) gives each one's type, labels and meaning.

| Metric | What |
|---|---|
| `rpgapi_requests_total` | requests, by tenant, environment, operation and status |
| `rpgapi_request_duration_seconds` | time of a request (histogram) |
| `rpgapi_backend_calls_total` | calls of a program, by backend and outcome |
| `rpgapi_backend_call_duration_seconds` | time of a call (histogram) |
| `rpgapi_requests_in_flight` | requests in the pipeline now |
| `rpgapi_pool_connections` | connections of an ibmi environment's pool: in use, idle, max |
| `rpgapi_reloads_total` | reloads of the bundle files: switched, refused, failed |
| `rpgapi_bundle_info` | the bundles served now |
| `rpgapi_tls_certificate_expiry_seconds` | when the certificate expires, with TLS |
| `rpgapi_ready` | 1 while `/health/ready` answers 200 |
| `rpgapi_build_info` | the version and the commit of the gateway that runs |
| `rpgapi_start_time_seconds` | when the gateway started |
| `rpgapi_last_reload_timestamp_seconds`, `rpgapi_last_reload_duration_seconds` | when the bundles were last reloaded with each outcome, and how long it took |
| `rpgapi_operations` | the operations served now, by tenant |
| `rpgapi_request_size_bytes`, `rpgapi_response_size_bytes` | size of the body of a request and of an answer (histograms) |
| `process_*`, `jvm_*` | CPU, file descriptors, memory, garbage collection and threads, under the names Prometheus clients for Java use |

## JTOpen for the ibmi backend

This distribution does not contain JT400 (JTOpen, the IBM Toolbox for Java). The `ibmi` backend needs it at run time.
Operators obtain it themselves, under its own licence, the IBM Public License 1.0; the documentation explains how to download
and add it.

The image does not contain it either. A gateway with `mock` environments only does not need it.

Download the verified version from Maven Central into `lib/ext/` of the distribution, and check its SHA-256:

```
curl -fLo lib/ext/jt400-21.0.7.jar https://repo1.maven.org/maven2/net/sf/jt400/jt400/21.0.7/jt400-21.0.7.jar
echo "d2c06bba78d20b4733a3fabc9fe6ccabac337f7298bea95c6766108fa0b420f8  lib/ext/jt400-21.0.7.jar" | sha256sum -c -
```

On macOS, `shasum -a 256 -c -` in place of `sha256sum -c -`. The gateway itself downloads nothing.

- The folder is `lib/ext/` beside the distribution, or the folder that `SLAY400_GATEWAY_EXT` names. Only the files directly
  in it are looked at, only at start; a jar is JTOpen when it holds `com/ibm/as400/access/AS400.class`. It is loaded with the
  `ibmi` backend, by a class loader of their own; nothing else of the folder is loaded. The start line names the folder and
  the version found: `"ext":"…/lib/ext","jt400":"21.0.7"`.
- On Windows the jar is held open while the gateway runs and cannot be deleted or renamed: stop the gateway before you
  replace it.
- **Verified versions:** 21.0.7. Another version starts, with the warning GWY028.
- **No JTOpen** and an `ibmi` environment: the start (and `check`) stops with **GWY026**, which names the folder and this
  section. More than one JTOpen jar in the folder: GWY027. Other files in it are not loaded, with the warning GWY029.

## The container image

The `Dockerfile` builds an image from the distribution of the Maven build; nothing is compiled in the image. The base image
is Eclipse Temurin 21 (the Java runtime without a JDK) on Ubuntu 24.04, pinned by digest. A release publishes it to Docker
Hub as `generativearchitects/slay400`, for `linux/amd64` and `linux/arm64` (see [Release](#release)). To build it from a
checkout:

```
./mvnw -B package -DskipTests
docker build --build-arg REVISION=$(git rev-parse HEAD) -t gateway .
```

How to run it, what to mount, health, logs, stopping, JT400 and memory: the guide
[Run in a container](https://github.com/generativearchitects-ai/slay400/blob/main/docs/guides/run-in-a-container/index.md).

## Release

For the owner. `main` always carries a snapshot version (`0.1.0-SNAPSHOT` now). A release takes its version from a tag,
`v<version>`, and nowhere else: nothing is edited by hand before or after one. A release publishes:

- on the GitHub Release of the tag: `slay400-gateway-<version>.tar.gz`, `.zip` and their two `.sha256` files;
- on Docker Hub: `generativearchitects/slay400:<version>`, for `linux/amd64` and `linux/arm64`, and `latest` when the
  version has no pre-release part (`0.1.0` moves `latest`, `0.1.0-alpha.1` does not).

Neither holds JT400.

**Before the first release**, once: create the GitHub environment `release` with a required reviewer, and in it the secrets
`DOCKERHUB_USERNAME` and `DOCKERHUB_TOKEN` (a Docker Hub access token limited to the repository
`generativearchitects/slay400`). Do it before the first tag: GitHub creates an environment that a workflow names and that
does not exist, without any protection.

1. **Name the version once**, on a commit that is in `main`, by either way:
   - push a tag: `git tag v0.1.0-alpha.1 <commit> && git push origin v0.1.0-alpha.1`; or
   - in GitHub's page, "Draft a new release", choose a new tag `v0.1.0-alpha.1` and **publish** it. Publishing creates the
     tag, which starts the workflow; a release saved as a draft creates no tag and starts nothing (it is picked up once the
     tag exists).

   Prefer pushing the tag: a release published by hand has no archives until the workflow has attached them, after your
   approval, so `install.sh` and `install.ps1` without a version fail in that time if it is the latest release.
2. **You see** the `release` workflow start on the tag. Its job `check` runs `scripts/check_release_tag.py`: the form of the
   tag, that its commit is in `main`, that it is on the line of the snapshot, that every module agrees, and that Docker Hub
   has no image of this version.
3. **You see** the job `build`: it sets the version in its own checkout, builds and tests, names the archives, builds the
   image for both architectures, inspects it and runs the container test. Its log ends with the names and checksums of what
   will be published. Nothing is published yet.
4. **Approve** the job `publish` when GitHub asks for the environment `release` (up to 30 days). It checks that the secrets
   are there, attaches the four files to the GitHub Release of the tag (the one you made, or a new **draft**, marked as a
   pre-release for a version with a pre-release part), then pushes the image. The image is public from this moment. The job
   then reads every pushed tag back from Docker Hub and fails unless its digest is that of the image `build` checked and its
   platforms are exactly `linux/amd64` and `linux/arm64`.
5. **Publish the GitHub Release** if it is a draft: review the four files, then publish it. The workflow never changes
   whether an existing release is a draft, a pre-release or the latest.
6. **Check**: `docker run --rm generativearchitects/slay400:<version> --version` prints `slay400-gateway <version>`, and so
   does a gateway installed with `install.sh <version>`.

The guide [Run in a container](docs/guides/run-in-a-container/index.md) names a released version as an example value: it is
brought up to date in any pull request that touches the page, and no release depends on it.

After a release nothing is edited. When a line is finished, move `main` to the next snapshot with an ordinary pull request:
`./mvnw versions:set -DnewVersion=<next>-SNAPSHOT -DprocessAllModules=true -DgenerateBackupPoms=false -DupdateBuildOutputTimestamp=false`.

### When a step fails

| What failed | What is published | What to do |
|---|---|---|
| `check`: the tag's form, commit or line | nothing | Read the message. Delete the tag (and a release made with it), fix what it names (for another line, move `main` first) and tag again. |
| `check`: Docker Hub could not be asked | nothing | "Re-run failed jobs" later. |
| `check`: the image is already on Docker Hub | what was there before | Choose another version. |
| `build` | nothing | If the cause was passing (a download, the runner), "Re-run failed jobs". Otherwise fix it in `main` and release a new version. |
| `publish`: a secret is missing | nothing | Create it in the environment `release`, then "Re-run failed jobs". |
| `publish`: attaching the archives | perhaps some of the four files; no image | "Re-run failed jobs": the same release is found and files of the same name are replaced. |
| `publish`: the login or the push | the four files; the image tags that the log names | Fix the cause (an expired token, Docker Hub), then "Re-run failed jobs". |
| `publish`: the image read back is not the one checked, or cannot be read | the four files; the image tags that the log names, as they are on Docker Hub | The job cannot take them back. If it only could not read them, "Re-run failed jobs": it pushes the same image and reads again. If the digest or the platforms are wrong, [withdraw the image tags](#withdraw-an-image-tag). |
| "Re-run failed jobs" on an older release without a pre-release part, when a newer one exists | `latest` has moved back to the older release | Point `latest` at the newer release again, after `docker login`, with the command of [Withdraw an image tag](#withdraw-an-image-tag): `docker buildx imagetools create -t generativearchitects/slay400:latest generativearchitects/slay400:<newest version without a pre-release part>`. |

Use "Re-run failed jobs", not "Re-run all jobs", once a tag of the image is on Docker Hub: running `check` again refuses the
version. "Re-run failed jobs" publishes what `build` already checked; GitHub keeps it for 35 days.

### Withdraw an image tag

1. On Docker Hub, open `generativearchitects/slay400`, "Tags", and delete the tag of the version.
2. If `latest` was that image, delete `latest` too, or point it back at the release before, after `docker login`:
   `docker buildx imagetools create -t generativearchitects/slay400:latest generativearchitects/slay400:<earlier version>`.
3. Say it on the GitHub Release of the version (edit its text; turn it back into a draft or delete it to withdraw the
   archives too).
4. Release the correction as a new version. A copy that someone has already pulled stays with them.

### A build from a tag by hand

The same version as the workflow's, in a checkout of the tag, in one command (it edits the POMs there; commit nothing):

```
./mvnw versions:set -DnewVersion=0.1.0-alpha.1 -DprocessAllModules=true -DgenerateBackupPoms=false -DupdateBuildOutputTimestamp=false && ./mvnw package
```

Every pull request tries the whole release path with an invented tag of the snapshot's line (the `release-dry-run` job of
the `build` workflow), without a login, an upload or a push.

Contributions: see [CONTRIBUTING.md](CONTRIBUTING.md).

The project was called glow400 until 2026-11-16.

Licence: Business Source License 1.1 with an Additional Use Grant.

The slay400 name and logo are not licensed under the Business Source License; see `docs/assets/README.md`.
