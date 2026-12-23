---
title: Dashboards for the metrics
description: Start Prometheus and Grafana beside the gateway with one Compose file, and read one dashboard built on the gateway's metrics.
section: guides
slug: dashboards-for-the-metrics
order: 70
appliesTo: "0.1"
---

# Dashboards for the metrics

This page shows how to see the gateway's metrics as a dashboard, by starting the profile `metrics` of the Compose file in `companions/`: Prometheus scrapes the gateway, Grafana shows one dashboard. It is for someone who evaluates the gateway. **It is an example for evaluation, not for production**: no TLS, one Grafana password, data kept only as long as the containers live. It uses the mock and the `shop` bundle of the quickstart, so you need no IBM i. The commands are for a Linux or macOS host with Docker, Docker Compose and `curl`.

## What starts

The gateway writes its metrics at `/metrics` on the management listener, in the Prometheus text format (see the [metrics reference](/docs/reference/metrics/)). In this example Prometheus reads them every five seconds over the Compose network: the management port, 9090, is not published to your machine. Grafana has Prometheus as its data source and one dashboard, `slay400 gateway: metrics`, in the folder `slay400`. The dashboard uses only the metrics of the reference, and each panel's title names the metric it shows.

## Before you start

The first sections of [See your APIs in a viewer](/docs/guides/see-your-apis-in-a-viewer/) apply unchanged: get the files, set the version of the image and a Grafana password, and put the bundle in `bundles/`. They are:

<!-- snippet: examples/companions/commands.sh#get-files -->
```sh
git clone --depth 1 https://github.com/generativearchitects-ai/slay400.git
cd slay400/companions
```

<!-- snippet: examples/companions/commands.sh#version -->
```sh
export SLAY400_VERSION=0.1.0-alpha.3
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

<!-- snippet: examples/companions/commands.sh#metrics-start -->
```sh
docker compose --profile metrics up -d --wait
```

Give the dashboard something to show. This calls the operation ten times through the proxy, the published address of the API:

<!-- snippet: examples/companions/commands.sh#metrics-calls -->
```sh
for i in 1 2 3 4 5 6 7 8 9 10; do
  curl -s -o /dev/null http://127.0.0.1:8080/acme/test/orders/1001/status
done
```

Prometheus answers on `http://127.0.0.1:9091`. This asks it for the number of requests it has counted; the value is at least 10 once a scrape has seen the calls, which takes a few seconds:

<!-- snippet: examples/companions/commands.sh#metrics-query -->
```sh
curl -s -G http://127.0.0.1:9091/api/v1/query --data-urlencode 'query=sum(rpgapi_requests_total)'
```

## Read the dashboard

Open `http://127.0.0.1:3000/` and sign in as `admin` with your password. Open Dashboards, the folder `slay400`, and `slay400 gateway: metrics`. It refreshes every five seconds and shows the last fifteen minutes. It has two rows: **The gateway**, about the process, and **The traffic**, about the requests.

### The gateway

The row at the top says which gateway runs and how it is doing. Its panels read the metrics of the process and of the JVM, which carry the names that dashboards made for a JVM already use (see the [metrics reference](/docs/reference/metrics/)):

- **Version and revision** (`rpgapi_build_info`): the version of the gateway and the commit it was built from, written `0.1.0 (abc1234...)`; `unknown` stands where the build does not know the commit. **Uptime** (`rpgapi_start_time_seconds`): the time since the gateway started, so a restart in the night shows as a small number.
- **Heap used against its limit** (`jvm_memory_used_bytes`, `jvm_memory_max_bytes`): the share of the largest heap that is in use. The gateway ends when the heap is full, as [Run in a container](/docs/guides/run-in-a-container/) says, so watch this one. **Open file descriptors against their limit** (`process_open_fds`, `process_max_fds`): the same for descriptors; the panel is empty on a system that does not give them.
- **Time in garbage collection** (`jvm_gc_collection_seconds`): the share of each second that each collector uses. **Threads** (`jvm_threads_current`, `jvm_threads_daemon`): the threads of the JVM, all and daemon. **CPU in cores** (`process_cpu_seconds_total`): the CPU time the process uses, as a number of cores.

These panels, and the three that the next section names as needing a newer release, need a release that writes these metrics. The example version used in this guide, `0.1.0-alpha.3`, is older: with it the row is empty and the other panels are as described. Set `SLAY400_VERSION` to a release that has them to see all of it.

### The traffic

From the top left:

- Four figures. **Ready** (`rpgapi_ready`) says "ready" while the gateway's readiness check answers 200. **Requests in flight** (`rpgapi_requests_in_flight`) is the number of requests in the pipeline now. **Certificate expires in days** (`rpgapi_tls_certificate_expiry_seconds`) reads "no TLS" here: the metric exists only when the API listener has a certificate. **Bundles served now** (`rpgapi_bundle_info`) is a table with one row per bundle: tenant `acme`, name `shop`, its version.
- **Requests per second by status** (`rpgapi_requests_total`): after your calls, one line for status `200`, rising and falling back to zero. **Request duration percentiles** (`rpgapi_request_duration_seconds`): p50, p95 and p99, a few milliseconds for the mock.
- **Backend calls per second by outcome** (`rpgapi_backend_calls_total`): one line, `ok`. **Backend call duration percentiles** (`rpgapi_backend_call_duration_seconds`): the time the mock took.
- **Pool connections by state** (`rpgapi_pool_connections`): empty here, because the pool belongs to an `ibmi` environment. **Reloads by outcome** (`rpgapi_reloads_total`): empty until you put a new version of the bundle in `bundles/` (see [Run in a container](/docs/guides/run-in-a-container/)), then one `switched`.
- **Request size percentiles** (`rpgapi_request_size_bytes`) and **Response size percentiles** (`rpgapi_response_size_bytes`), marked as needing a newer release: p50, p95 and p99 of the size of the body of a request and of an answer. A call without a body is 0 bytes for the request. **Last reload duration by outcome** (`rpgapi_last_reload_duration_seconds`), also needing a newer release: how long the last reload with each outcome took; empty until the first reload.

The health checks, the reads of `/metrics` and the descriptions of the APIs are not requests of the API and are not in these panels, as the reference says.

## Stop it

This also forgets the collected data:

<!-- snippet: examples/companions/commands.sh#metrics-stop -->
```sh
docker compose --profile metrics down -v
```

## Where to look next

- [Metrics reference](/docs/reference/metrics/): every metric, its type and labels.
- [Collect and search the logs](/docs/guides/collect-and-search-the-logs/): the same Grafana, with the log lines; start both profiles together to have both dashboards.
- [TLS and the management listener](/docs/guides/tls-and-metrics/): the listener Prometheus reads, and the certificate metric.
