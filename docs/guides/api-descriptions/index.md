---
title: Show your APIs to developers
description: Let the gateway tell developers which APIs it serves, hand them the OpenAPI documents, and switch it off when you do not want that.
section: guides
slug: api-descriptions
order: 50
appliesTo: "0.1"
---

# Show your APIs to developers

This page shows what the gateway says about the APIs it serves: a listing for a person or a program, and the OpenAPI document of each API, which a developer opens in the viewer or the code generator of their choice. It is for whoever runs the gateway and has to tell its users what they can call. It uses the mock and the `shop` bundle of the quickstart, so you need no IBM i.

## Start the gateway

The first steps are those of [Serve with a mock](/docs/get-started/serve-with-a-mock/), in a new folder: install the tools, make the bundle, write the configuration and start the gateway.

<!-- snippet: examples/api-descriptions/steps.sh#install-slay400 -->
```sh
curl -fsSL https://raw.githubusercontent.com/generativearchitects-ai/slay400-core/main/install.sh | sh
export PATH="$HOME/.slay400/bin:$PATH"
```

It prints:

<!-- snippet: examples/api-descriptions/expected/install-slay400.out -->
```text
slay400 <slay400 version> installed in <workdir>/_home/.slay400/<slay400 version>
Add this to your shell profile, or run it in your current shell:
  export PATH="<workdir>/_home/.slay400/bin:$PATH"
Then check with: slay400 --version
```

<!-- snippet: examples/api-descriptions/steps.sh#install-gateway -->
```sh
curl -fsSL https://raw.githubusercontent.com/generativearchitects-ai/slay400/main/install.sh | sh
export PATH="$HOME/.slay400-gateway/bin:$PATH"
```

It prints:

<!-- snippet: examples/api-descriptions/expected/install-gateway.out -->
```text
slay400-gateway <version> installed in <workdir>/_home/.slay400-gateway/<version>
Add this to your shell profile, or run it in your current shell:
  export PATH="<workdir>/_home/.slay400-gateway/bin:$PATH"
Then check with: slay400-gateway --version
```

<!-- snippet: examples/api-descriptions/steps.sh#bundle -->
```sh
slay400 init
slay400 bundle --name shop --version 1.0.0 --out build/shop-1.0.0.rpgapi
```

It prints:

<!-- snippet: examples/api-descriptions/expected/bundle.out -->
```text
0 errors, 0 warnings, 0 notes
apis/ITEMQTY/api.yaml:1:1: warning OVL006: Operation itemqty has no error mapping: a business error reported by the program is returned as a success
0 errors, 1 warning, 0 notes
```

<!-- snippet: examples/api-descriptions/steps.sh#config -->
```sh
cat > config.yaml <<'YAML'
tenants:
  acme:
    bundles: [./build/shop-1.0.0.rpgapi]
    environments:
      test: { code: T0001, backend: mock }
YAML
```

<!-- snippet: examples/api-descriptions/steps.sh#start -->
```sh
slay400-gateway run --config config.yaml > gateway.log 2>&1 &
gateway=$!
until curl -fs -o /dev/null http://127.0.0.1:8080/health/ready; do sleep 1; done
```

Nothing is configured for what follows: the gateway describes its APIs by default.

## Ask for the listing

The address is `/<tenant>/<environment>/openapi`, here the tenant `acme` and the environment `test`. A program gets JSON:

<!-- snippet: examples/api-descriptions/steps.sh#listing -->
```sh
curl -s http://127.0.0.1:8080/acme/test/openapi
```

It prints:

<!-- snippet: examples/api-descriptions/expected/listing.out -->
```text
{
  "tenant": "acme",
  "environment": "test",
  "apis": [
    {
      "bundle": "shop",
      "bundleVersion": "1.0.0",
      "name": "itemqty",
      "title": "itemqty",
      "document": "/acme/test/openapi/shop/itemqty.yaml",
      "operations": [
        {"method": "POST", "path": "/acme/test/items/{sku}/quantity", "summary": "Sets the quantity of an item in a warehouse"}
      ]
    },
    {
      "bundle": "shop",
      "bundleVersion": "1.0.0",
      "name": "ordstatus",
      "title": "ordstatus",
      "document": "/acme/test/openapi/shop/ordstatus.yaml",
      "operations": [
        {"method": "GET", "path": "/acme/test/orders/{orderNumber}/status", "summary": "Returns the status of a purchase order"}
      ]
    }
  ]
}
```

Each API has the bundle and the version it comes from, the address of its document, and its operations with the path as a client calls it, the tenant and the environment included. To read only the operations:

<!-- snippet: examples/api-descriptions/steps.sh#operations -->
```sh
curl -s http://127.0.0.1:8080/acme/test/openapi | grep '"path"'
```

It prints:

<!-- snippet: examples/api-descriptions/expected/operations.out -->
```text
        {"method": "POST", "path": "/acme/test/items/{sku}/quantity", "summary": "Sets the quantity of an item in a warehouse"}
        {"method": "GET", "path": "/acme/test/orders/{orderNumber}/status", "summary": "Returns the status of a purchase order"}
```

A person who opens the same address in a browser gets a plain page: the browser asks for `text/html`, and the gateway answers with one. This asks the same way:

<!-- snippet: examples/api-descriptions/steps.sh#listing-html -->
```sh
curl -s -H 'Accept: text/html' http://127.0.0.1:8080/acme/test/openapi
```

It prints:

<!-- snippet: examples/api-descriptions/expected/listing-html.out -->
```text
<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<title>APIs of acme / test</title>
</head>
<body>
<h1>APIs of acme / test</h1>
<h2>itemqty</h2>
<p>API itemqty, bundle shop 1.0.0. <a href="/acme/test/openapi/shop/itemqty.yaml">OpenAPI document</a></p>
<ul>
<li><code>POST /acme/test/items/{sku}/quantity</code> Sets the quantity of an item in a warehouse</li>
</ul>
<h2>ordstatus</h2>
<p>API ordstatus, bundle shop 1.0.0. <a href="/acme/test/openapi/shop/ordstatus.yaml">OpenAPI document</a></p>
<ul>
<li><code>GET /acme/test/orders/{orderNumber}/status</code> Returns the status of a purchase order</li>
</ul>
</body>
</html>
```

The page has no script, no style and no external reference, and it fetches nothing: it is a list with links.

## Fetch one document

The address of a document is `/<tenant>/<environment>/openapi/<bundle>/<api>.yaml`. This saves the document of `ordstatus` and shows its first lines:

<!-- snippet: examples/api-descriptions/steps.sh#document -->
```sh
curl -s -o ordstatus.yaml http://127.0.0.1:8080/acme/test/openapi/shop/ordstatus.yaml
head -n 8 ordstatus.yaml
```

It prints:

<!-- snippet: examples/api-descriptions/expected/document.out -->
```text
openapi: "3.1.0"
info:
  title: ordstatus
  version: "1.0.0"
servers:
  - url: "/acme/test"
paths:
  "/orders/{orderNumber}/status":
```

This is the OpenAPI document of the bundle, as `slay400 bundle` packed it, with one difference: `servers` names `/acme/test`, so that a viewer sends its calls to the gateway that served the document. The `servers` of the bundle has the tenant and the environment as variables, which the gateway knows and a viewer does not.

## Check that it has not changed

Every answer has an `ETag` that changes when the gateway serves other bundles, and only then. A client that asks again with `If-None-Match` and the tag it has gets 304 and no body. This asks twice, and prints the status of each:

<!-- snippet: examples/api-descriptions/steps.sh#unchanged -->
```sh
curl -s -o /dev/null -w '%{http_code}\n' http://127.0.0.1:8080/acme/test/openapi/shop/ordstatus.yaml
tag=$(curl -sI http://127.0.0.1:8080/acme/test/openapi/shop/ordstatus.yaml | tr -d '\r' | sed -n 's/^[Ee][Tt]ag: //p')
curl -s -o /dev/null -w '%{http_code}\n' -H "If-None-Match: $tag" http://127.0.0.1:8080/acme/test/openapi/shop/ordstatus.yaml
```

It prints:

<!-- snippet: examples/api-descriptions/expected/unchanged.out -->
```text
200
304
```

When a new version of a bundle is placed in the folder the gateway watches, the listing, the documents and the routes change in the same moment: they are read from the same set of bundles, so the listing never names an operation the gateway does not serve.

## Open a document in a viewer

The gateway has no viewer of its own, and it sends no `Access-Control-*` header, so a viewer served from another address cannot read these answers from a browser. This counts the headers of that kind on a request that says it comes from another origin:

<!-- snippet: examples/api-descriptions/steps.sh#no-cors -->
```sh
curl -si -H 'Origin: https://viewer.example' http://127.0.0.1:8080/acme/test/openapi | grep -ci '^access-control-' || true
```

It prints:

<!-- snippet: examples/api-descriptions/expected/no-cors.out -->
```text
0
```

Save the document, as the previous section did, and open the file in a viewer that runs on your computer. One way is `npx @redocly/cli preview-docs ordstatus.yaml`, a viewer that is a package; it is not run here because it downloads that package.

Any viewer, editor or generator that reads an OpenAPI file works the same way. The file names the gateway in `servers`, as a path: a viewer that is not served by the gateway needs the address of the gateway in front of it, such as `http://127.0.0.1:8080/acme/test`, which it takes from you.

## Hide the descriptions

To publish nothing, set `server.openapi.enabled` to `false` in the configuration. This writes a second configuration with that setting and other ports, starts a second gateway with it, asks it for the listing and for an operation, and stops it:

<!-- snippet: examples/api-descriptions/steps.sh#hide -->
```sh
cat > hidden.yaml <<'YAML'
server:
  port: 8081
  openapi:
    enabled: false
management:
  port: 9091
tenants:
  acme:
    bundles: [./build/shop-1.0.0.rpgapi]
    environments:
      test: { code: T0001, backend: mock }
YAML
slay400-gateway run --config hidden.yaml > hidden.log 2>&1 &
hidden=$!
until curl -fs -o /dev/null http://127.0.0.1:8081/health/ready; do sleep 1; done
curl -s -o /dev/null -w '%{http_code}\n' http://127.0.0.1:8081/acme/test/openapi
curl -s -o /dev/null -w '%{http_code}\n' http://127.0.0.1:8081/acme/test/orders/1001/status
kill "$hidden"
```

It prints:

<!-- snippet: examples/api-descriptions/expected/hide.out -->
```text
404
200
```

The listing is 404 and the operation is still served. The address stays reserved: a bundle whose route begins with `openapi` is refused whether the descriptions are on or off, so that turning them on later cannot take over a route someone already uses.

## Stop the gateway

<!-- snippet: examples/api-descriptions/steps.sh#stop -->
```sh
kill "$gateway"
```

To clean up, delete the folder.

## Where to look next

- [URLs and routes](/docs/reference/urls-and-routes/): every status, header and rule of these addresses.
- [Configuration](/docs/reference/configuration/): the `server.openapi` section.
- [Errors](/docs/reference/errors/): `GWY031`, the refusal of a route that begins with `openapi`.
