---
title: See your APIs in a viewer
description: Start the gateway beside Swagger UI with one Compose file, and call its APIs from the viewer with Try it out.
section: guides
slug: see-your-apis-in-a-viewer
order: 60
appliesTo: "0.1"
---

# See your APIs in a viewer

This page shows how to see the APIs of the gateway in Swagger UI, with "Try it out" working, by starting the profile `apis` of the Compose file in `companions/`. It is for someone who evaluates the gateway and wants to look at what it serves, beside a tool they know. **It is an example for evaluation, not for production**: no TLS, no authentication, and one reverse proxy that makes the viewer and the gateway one address. It uses the mock and the `shop` bundle of the quickstart, so you need no IBM i. The commands are for a Linux or macOS host with Docker, Docker Compose and `curl`.

## What it is, and why a proxy

The gateway publishes the OpenAPI document of each API (see [Show your APIs to developers](/docs/guides/api-descriptions/)) and ships no viewer. It also sends no `Access-Control-*` header, on purpose: a page from another address could otherwise read a company's API descriptions through a developer's browser. So a viewer served from its own address cannot read the documents.

The example does what an operator would do. One reverse proxy is the only published address, `http://127.0.0.1:8080`. It serves Swagger UI at `/` and passes every address of the form `/<tenant>/<environment>/…` to the gateway. The viewer, the documents and the API calls then have one origin. The documents name their server as a path (`/acme/test`), so "Try it out" calls the gateway through the proxy with no further setting. This arrangement is for a developer's machine or an internal network.

## Before you start

You need the bundle `build/shop-1.0.0.rpgapi` of the [quickstart](/docs/get-started/quickstart/), the one that the guide [Run in a container](/docs/guides/run-in-a-container/) makes in "Get a bundle". You also need a version of the gateway's image: take one from the [tags on Docker Hub](https://hub.docker.com/r/generativearchitects/slay400/tags).

## Get the files

The files are in the `companions/` folder of the gateway's repository. The bundle is expected in `build/` beside it, so keep your `build/` folder where `slay400 bundle` wrote it, or copy it to `slay400/build/` after the clone:

<!-- snippet: examples/companions/commands.sh#get-files -->
```sh
git clone --depth 1 https://github.com/generativearchitects-ai/slay400.git
cd slay400/companions
```

Set the version of the image once. `0.1.0-alpha.3` is an example, and the first release this guide works with: the viewer needs the descriptions of the APIs (`/openapi`), which arrived in `0.1.0-alpha.3`, so use that release or a later one.

<!-- snippet: examples/companions/commands.sh#version -->
```sh
export SLAY400_VERSION=0.1.0-alpha.3
```

The Compose file also asks for a password for Grafana, even for this profile, because it reads the whole file; none is in the repository, and the file refuses to start without one. Choose one:

<!-- snippet: examples/companions/commands.sh#password -->
```sh
read -rs -p 'A password for Grafana: ' GRAFANA_ADMIN_PASSWORD; echo
export GRAFANA_ADMIN_PASSWORD
```

Put the bundle where the gateway looks for it. The gateway's user is not yours, so the folder and the file must be readable by others:

<!-- snippet: examples/companions/commands.sh#bundle -->
```sh
mkdir -p bundles
cp ../build/shop-1.0.0.rpgapi bundles/shop.rpgapi
chmod 755 bundles
chmod 644 bundles/shop.rpgapi
```

## Start it

This pulls the pinned images the first time, starts the gateway, Swagger UI and the proxy, and waits until the gateway is ready:

<!-- snippet: examples/companions/commands.sh#apis-start -->
```sh
docker compose --profile apis up -d --wait
```

Open `http://127.0.0.1:8080/` in a browser. You see Swagger UI with a selector at the top right that offers two definitions, `ordstatus` and `itemqty`. Choose `ordstatus`: the page shows its title, a server named `/acme/test`, and one operation, `GET /orders/{orderNumber}/status`. Open it, choose "Try it out", enter `1001` for `orderNumber` and choose "Execute": under "Server response" the code is `200` and the body is `{"status":"S","deliveryDate":"2026-11-20"}`, the mock's answer. The request that the page shows with `curl` has the address `http://127.0.0.1:8080/acme/test/orders/1001/status`: the call went through the proxy to the gateway.

The same three things from a terminal: the gateway's listing, the first lines of one document, and a call:

<!-- snippet: examples/companions/commands.sh#apis-call -->
```sh
curl -s http://127.0.0.1:8080/acme/test/openapi | grep '"document"'
curl -s http://127.0.0.1:8080/acme/test/openapi/shop/ordstatus.yaml | head -n 6
curl -s -w '\n' http://127.0.0.1:8080/acme/test/orders/1001/status
```

## List your own APIs

Swagger UI lists the documents that `compose.yaml` names in `URLS` for the service `swagger-ui`: the two of the example. To list yours, read the JSON listing of the gateway, `/<tenant>/<environment>/openapi`: every API in it has a `document` address, such as `/acme/test/openapi/shop/ordstatus.yaml`. Put one `{"url": …, "name": …}` per API into `URLS`, and start the profile again:

<!-- snippet: examples/companions/swagger-urls.txt -->
```text
[{"url":"/acme/test/openapi/shop/ordstatus.yaml","name":"ordstatus"}, {"url":"/acme/test/openapi/shop/itemqty.yaml","name":"itemqty"}]
```

A different tenant or environment, or a gateway configuration of your own, goes in `gateway/gateway.yaml`; the proxy passes any `/<tenant>/<environment>/…` address.

## Stop it

<!-- snippet: examples/companions/commands.sh#apis-stop -->
```sh
docker compose --profile apis down
```

## Where to look next

- [Dashboards for the metrics](/docs/guides/dashboards-for-the-metrics/) and [Collect and search the logs](/docs/guides/collect-and-search-the-logs/): the other two profiles, which you can start together with this one.
- [Show your APIs to developers](/docs/guides/api-descriptions/): the listing and the documents, and how to hide them.
- [URLs and routes](/docs/reference/urls-and-routes/): every address the gateway answers.
