---
title: URLs and routes
description: The addresses the gateway serves, how a request finds its operation, and what each listener answers.
section: reference
slug: urls-and-routes
order: 40
appliesTo: "0.1"
---

# URLs and routes

Every address the gateway serves, and how it matches a request with an operation.

## The API listener

| Address | What |
|---|---|
| `/<tenant>/<environment>/<route>` | An operation: the tenant and the environment of the configuration, then the route of the operation's `api.yaml` |
| `/<tenant>/<environment>/openapi` | The listing of the APIs the tenant serves in that environment: JSON for a program, a plain page for a person (see [the descriptions](#the-descriptions-of-the-apis)) |
| `/<tenant>/<environment>/openapi/<bundle>/<api>.yaml` | The OpenAPI document of one API of a bundle |
| `/health/live` | `{"status":"ok"}` while the gateway runs, from the moment it listens until it exits |
| `/health/ready` | `{"status":"ok"}` while the API listener accepts connections and serves its bundles; before that, and from the moment a stop begins, 503 with the problem body of `service-unavailable` |

This is the shape of the address of the operation `ORDSTATUS` of the examples, for the tenant `acme` and the environment `test`; it is a shape, not a command:

```text
GET /acme/test/orders/{orderNumber}/status
```

The route, `/orders/{orderNumber}/status`, and the method come from `api.yaml`, as the OpenAPI document of the bundle publishes them. The API listener never serves `/metrics`. `health` cannot be the name of a tenant.

## The descriptions of the APIs

The gateway serves, on the API listener, what it knows about the APIs it serves; the management listener never does (404). They are on by default and `server.openapi.enabled: false` hides them (see the [configuration reference](/docs/reference/configuration/)); with the switch off both addresses are 404, and `openapi` stays reserved.

- `/<tenant>/<environment>/openapi` answers 200 with the listing: for each API, its bundle and version, its name and title, the address of its document and its operations with method, path and summary. The body is JSON, unless the `Accept` header of the request prefers `text/html`, and then it is a plain page with no script, no style and no external reference. The response carries `Vary: Accept`.
- `/<tenant>/<environment>/openapi/<bundle>/<api>.yaml` answers 200 with the OpenAPI document of the bundle, as `application/yaml`. It is the document of the bundle with one change: its `servers` names `/<tenant>/<environment>`, so that a viewer calls the gateway that served it. An API the bundle has no document for is listed without an address, and its address is 404.
- Only GET and HEAD are served; another method is 405 with `Allow: GET, HEAD`, and an unknown tenant, environment, bundle or API is 404. The query is ignored.
- Both carry an `ETag`, which changes only when the served bundles change, and `Cache-Control: no-cache`; a request with a matching `If-None-Match` gets 304 with no body.
- They are logged, but they are not operations: they do not count in `rpgapi_requests_total` or in the requests in flight.
- The gateway sends no `Access-Control-*` header, and an `OPTIONS` request is 405: a page of another origin cannot read these answers.
- The first segment `openapi` is reserved: a bundle with a route that begins with it is refused, with diagnostic `GWY031` (see the [errors reference](/docs/reference/errors/)).

## The management listener

Plain HTTP, `127.0.0.1:9090` by default (`management`). It serves `/health/live` and `/health/ready`, with the same meaning as on the API listener, and `/metrics`, the metrics in the Prometheus text format (see the [metrics reference](/docs/reference/metrics/)); never an operation: any other address is 404. `management.port: 0` turns it off.

## How a route is matched

What follows the tenant and the environment is matched with the routes of the tenant's bundles:

- The path is split at `/`, and each segment is percent-decoded once. A segment that does not decode, that decodes to something with `/` or a control character, or that is longer than 4096 characters, matches nothing.
- A placeholder, such as `{orderNumber}`, matches one or more characters of a segment, but not `.` or `..` alone. A segment can mix text and a placeholder, as in `/files/{name}.json`.
- Nothing is normalised: `..`, an empty segment, a trailing slash and repeated slashes match only a route that has them. Case matters.
- A literal segment wins over a placeholder, and a segment with more literal text wins over one with less. When the best choice leads nowhere, the next is tried.
- The first complete match is the route, whatever its methods. If it has no operation for the method of the request, the answer is 405, with the header `Allow`.

No match is 404, and so is an unknown tenant or environment. See the [errors reference](/docs/reference/errors/) for both bodies.

## Parameters

Where each parameter of an operation travels is in its `api.yaml`: in the path (a placeholder of the route), in the query, in a header, or in the JSON body. The OpenAPI document of the bundle lists them for each operation.

## Headers of every response

- `X-Correlation-Id`: the value the request sent in the same header, when it is one value of 1 to 64 letters, digits, `.`, `_` and `-`; otherwise one the gateway makes. The access line and the body of an error carry the same value.
- `Content-Type`: `application/json` for an answer, `application/problem+json` for an error.
