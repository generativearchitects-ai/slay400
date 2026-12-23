# Companions for the gateway

**For evaluation, not for production.** This folder starts the gateway beside well-known tools so that you can see its APIs, its metrics and its logs within minutes. There is no TLS, no authentication of the tools beyond Grafana's password, no retention worth keeping, and nothing here is hardened or supported as a deployment. Every published port is on `127.0.0.1` only.

The gateway in it is the released image with the mock backend and the bundle of the [quickstart](https://github.com/generativearchitects-ai/slay400-core), so the whole runs without an IBM i. The gateway itself does not change and ships none of these tools (decision 175: no viewer, no dashboard, no log store).

## The profiles

One Compose file, `compose.yaml`; start only what you want.

| Profile | What starts beside the gateway | What you see | Guide |
|---|---|---|---|
| `apis` | Swagger UI, and one reverse proxy | the APIs in a viewer, with "Try it out" working, at http://127.0.0.1:8080/ | [See your APIs in a viewer](../docs/guides/see-your-apis-in-a-viewer/index.md) |
| `metrics` | Prometheus and Grafana | a dashboard of the gateway at http://127.0.0.1:3000/ | [Dashboards for the metrics](../docs/guides/dashboards-for-the-metrics/index.md) |
| `logs` | Grafana Alloy, Loki and Grafana | the gateway's log lines, searchable by their fields, at http://127.0.0.1:3000/ | [Collect and search the logs](../docs/guides/collect-and-search-the-logs/index.md) |

The reverse proxy is in every profile: it is the only published address of the APIs (http://127.0.0.1:8080), so that you can call the gateway while you look at its metrics or its logs.

## Start

You need Docker with Compose, and `curl`. Put the bundle of the quickstart, `shop-1.0.0.rpgapi`, in a folder `build` beside this one (the [quickstart](https://github.com/generativearchitects-ai/slay400-core) or the guide "Run in a container" make it). Then:

```sh
export SLAY400_VERSION=0.1.0-alpha.3        # a release of generativearchitects/slay400: see its tags on Docker Hub
read -rs GRAFANA_ADMIN_PASSWORD; export GRAFANA_ADMIN_PASSWORD   # a password of your choice, for Grafana
mkdir -p bundles && cp ../build/shop-1.0.0.rpgapi bundles/shop.rpgapi && chmod 755 bundles && chmod 644 bundles/shop.rpgapi
docker compose --profile apis up -d --wait
```

Both variables are required by the file as a whole, whatever profile you start: without them Compose stops with a message that says what to set. The password is yours; none is in this repository, and Grafana does not allow anonymous access. The user is `admin`. Stop with `docker compose --profile apis down` (add `-v` to forget the collected data).

## The images

Every image besides the gateway's is pinned by the digest of its index, so that a rebuilt tag cannot change what you run; the version is in the name and in `compose.yaml`. `ci/companions_digests.py` asks Docker Hub, read-only, whether a pin is still what its tag means. This repository only names these images: it does not hold, copy, change or redistribute their code. You pull them from their publishers, under their licences.

| Image | Version | Digest of its index | Licence | Profile |
|---|---|---|---|---|
| `nginx` | 1.30.9-alpine | `sha256:83cc137be6094da4a311e2882a048eb15d463ff06250f4c05dd611d27468bdce` | BSD-2-Clause | all |
| `swaggerapi/swagger-ui` | v5.36.0 | `sha256:a6c9dae9b7bf7aa691ad8cf76574d0a9c3c8ce6e0d3946d6bb55acc36f24c4e5` | Apache-2.0 | `apis` |
| `prom/prometheus` | v3.17.0 | `sha256:a6f2ddb4d32d78318cb4b13444db5bc15121785be19b74599ae1067a9a20761c` | Apache-2.0 | `metrics` |
| `grafana/grafana` | 13.3.3 | `sha256:0446304a3080a17bd1a795e37471547791d04ca3a72f40279013202e04a61e64` | AGPL-3.0 | `metrics`, `logs` |
| `grafana/alloy` | v1.23.0 | `sha256:b209f37fad4426ba7ce4bc9911a5b4db3d369502543558845c7d3699fd48fb74` | Apache-2.0 | `logs` |
| `grafana/loki` | 3.6.24 | `sha256:d17f748c4d41d613de015ffff0c1625f135dd1a0c21a2df88541c7448c4b043c` | AGPL-3.0 | `logs` |

Grafana and Loki are under the GNU Affero General Public License 3.0. If you change them or offer them to others as a service, their licence has duties for you; reading and using them on your own machine, as here, does not change anything about the gateway. The gateway image is `generativearchitects/slay400`, under the Business Source License 1.1 with its Additional Use Grant, and its version is the one you set.

## What the files do

| File | What it is |
|---|---|
| `compose.yaml` | the services, the profiles, the pins |
| `gateway/gateway.yaml` | the gateway's configuration: the mock, one tenant, one environment |
| `bundles/` | where the bundle `shop.rpgapi` goes (not in the repository) |
| `proxy/default.conf` | the reverse proxy: the viewer at `/`, the gateway at `/{tenant}/{environment}/…` |
| `prometheus/prometheus.yml` | scrapes `/metrics` of the management port over the Compose network |
| `grafana/provisioning/`, `grafana/dashboards/` | the data sources and the two dashboards, built only on the metrics and the log fields of the references |
| `loki/loki.yaml`, `alloy/config.alloy` | the log store, and the collector that reads the gateway's two streams |

The management port of the gateway (9090) and its API port (8080) are not published to your machine; the other containers reach them on the Compose network.

## Two things to know

- **The Docker socket.** To read the logs of a container, Alloy needs the Docker socket, which `compose.yaml` mounts read-only into that one container. Read-only on the socket still lets a process list every container on the machine and read their logs and their environment, and a bug in it is a way into the Docker daemon. That is acceptable for an evaluation on your own machine and is not what to do in production, where the platform's own log collection (the logging driver, a node agent, your cloud's collector) reads the gateway's standard output and standard error without it.
- **No CORS header.** The gateway sends none (decision 175), so that a page from elsewhere cannot read a company's API descriptions through a developer's browser. A viewer on another address could not read the documents; the proxy makes the viewer, the documents and the calls one origin. That arrangement is for a developer's machine or an internal network.

## Licence of these files

The files of this folder are examples for people to copy. They carry `SPDX-License-Identifier: Apache-2.0` and you may use them under the Apache License 2.0 (decision 178), apart from the gateway itself, which stays under its own licence. The dashboards are JSON, which has no comments: their `description` field holds the same identifier.
