---
title: Collect and search the logs
description: Start Grafana Alloy, Loki and Grafana beside the gateway with one Compose file, and search its log lines by their fields.
section: guides
slug: collect-and-search-the-logs
order: 80
appliesTo: "0.1"
---

# Collect and search the logs

This page shows how to collect the gateway's log lines and search them by their fields, by starting the profile `logs` of the Compose file in `companions/`: Grafana Alloy reads the container's two streams and sends them to Loki, and Grafana shows them. It is for someone who evaluates the gateway. **It is an example for evaluation, not for production**: no TLS, one Grafana password, data kept only as long as the containers live, and a tool that reads the Docker socket (below). It uses the mock and the `shop` bundle of the quickstart, so you need no IBM i. The commands are for a Linux or macOS host with Docker, Docker Compose and `curl`.

## What starts

Every line the gateway writes is one JSON object (see the [logs reference](/docs/reference/logs/)): on standard output the access line of each request and the events, on standard error the log records. Alloy discovers the gateway's container, reads both streams and sends the lines to Loki as they are. Grafana has Loki as a data source and one dashboard, `slay400 gateway: logs`, in the folder `slay400`. Two fields are labels, because they have few values: `level` and `event`. Every other field stays in the line and is found with `| json`: `tenant`, `environment`, `operation`, `status`, `correlationId` and the rest.

## The Docker socket

Reading the logs of a container needs the Docker socket. `compose.yaml` mounts it read-only into the collector, Alloy, and into no other container. Read-only does not make it harmless: a process that can read the socket can list every container on the machine and read their logs and their environment, and a flaw in that process is a way to the Docker daemon. For an evaluation on your own machine that is acceptable. In production, do not mount the socket: use what your platform gives, such as the logging driver, a collector on each node, or your cloud's log service, all of which read the gateway's standard output and standard error as they are.

## Before you start

Do the same as for the other profiles: get the files, set the version of the image and a Grafana password, and put the bundle in `bundles/`.

<!-- snippet: examples/companions/commands.sh#get-files -->
```sh
git clone --depth 1 https://github.com/generativearchitects-ai/slay400.git
cd slay400/companions
```

<!-- snippet: examples/companions/commands.sh#version -->
```sh
export SLAY400_VERSION=0.1.0-alpha.1
```

<!-- snippet: examples/companions/commands.sh#password -->
```sh
read -rs -p 'A password for Grafana: ' GRAFANA_ADMIN_PASSWORD; echo
export GRAFANA_ADMIN_PASSWORD
```

<!-- snippet: examples/companions/commands.sh#bundle -->
```sh
mkdir -p bundles
cp ../build/shop-1.0.0.rpgapi bundles/shop.rpgapi
chmod 755 bundles
chmod 644 bundles/shop.rpgapi
```

## Start it

<!-- snippet: examples/companions/commands.sh#logs-start -->
```sh
docker compose --profile logs up -d --wait
```

Make a call with a correlation id of your own. The gateway uses the value of `X-Correlation-Id` when it is one value of 1 to 64 letters, digits, `.`, `_` and `-`, so the line of this call can be found by it. Alloy finds the container a few seconds after it starts; a call made before that is not read, so if the search below finds nothing, make the call again:

<!-- snippet: examples/companions/commands.sh#logs-call -->
```sh
curl -s -o /dev/null -H 'X-Correlation-Id: companions-guide-1' http://127.0.0.1:8080/acme/test/orders/1001/status
```

Loki answers on `http://127.0.0.1:3100`. This asks it for the line of that call by its field:

<!-- snippet: examples/companions/commands.sh#logs-query -->
```sh
curl -s -G http://127.0.0.1:3100/loki/api/v1/query_range \
  --data-urlencode 'query={service="gateway"} | json | correlationId="companions-guide-1"'
```

The answer is a JSON object whose `data.result` holds one stream with the access line: the `time`, `tenant` `acme`, `environment` `test`, `operation` `ordstatus`, `method` `GET`, the `route`, `status` `200`, `durationMs` and the `correlationId` you sent.

## Search in Grafana

Open `http://127.0.0.1:3000/` and sign in as `admin` with your password. Open Dashboards, the folder `slay400`, and `slay400 gateway: logs`. From the top:

- **Requests per minute by status**: a count of access lines by `status`, from the query `{service="gateway"} | json | status != ""`.
- **Warnings and errors**: the lines with `level` `warning` or `error`, from `{service="gateway", level=~"warning|error"}`. A gateway that runs without trouble has none.
- **Requests of the last minutes**: the access lines, newest first, with their fields shown when you open a line. The box `correlation id` at the top of the dashboard narrows them to the lines whose `correlationId` contains what you type.

In Explore, with the data source Loki, the same queries are yours to change. A few forms, with the fields of the logs reference:

<!-- snippet: examples/companions/logql.txt -->
```text
{service="gateway"} | json | operation="ordstatus" | status >= 400
{service="gateway"} | json | tenant="acme" | environment="test" | durationMs > 100
{service="gateway", event="reloaded"}
```

## Stop it

This also forgets the collected lines:

<!-- snippet: examples/companions/commands.sh#logs-stop -->
```sh
docker compose --profile logs down -v
```

## Where to look next

- [Logs reference](/docs/reference/logs/): every field of the access line, the events and the log records.
- [Dashboards for the metrics](/docs/guides/dashboards-for-the-metrics/): the same Grafana, with the metrics; start both profiles together to have both dashboards.
- [Run in a container](/docs/guides/run-in-a-container/): how to read the same lines with `docker logs`.
