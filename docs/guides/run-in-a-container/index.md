---
title: Run in a container
description: Serve a bundle with the gateway's container image, publish a new version into it, and operate it.
section: guides
slug: run-in-a-container
order: 40
appliesTo: "0.1"
---

# Run in a container

This page shows how to serve a bundle with the gateway's container image, and how to check, update, watch and stop it. It is for an operator who knows Docker and has a bundle. It uses the mock, so you need no IBM i, except in the section about a real one. The commands, and the file permissions that they set, are for a Linux host with Docker and `curl`.

## What the image is

The image `generativearchitects/slay400` holds the gateway under `/opt/slay400` and Java 21 (Eclipse Temurin, the runtime only) on Ubuntu 24.04. It holds no configuration, no bundle, no secret and no JT400. It runs as user `10001` and group `10001`, not as root. It is built for `linux/amd64` and `linux/arm64`.

The tags are listed on [Docker Hub](https://hub.docker.com/r/generativearchitects/slay400/tags): one for every release. Use an exact version. `latest` moves only with a release that is not a pre-release.

## What you mount

| Path in the container | What you mount there |
|---|---|
| `/etc/slay400/gateway.yaml` | The gateway's configuration file. Without it the gateway does not start. |
| `/var/lib/slay400/bundles` | A folder with your bundles (`*.rpgapi`). The configuration names it. |
| `/opt/slay400/ext` | A folder with the JT400 jar, only for an `ibmi` environment. |
| `/tmp` | A `tmpfs`. The gateway keeps private copies of the bundles it loads there; with a read-only root file system and no `tmpfs`, it cannot read a bundle (GWY021). |

The gateway listens on port `8080` for the APIs and on port `9090`, the management listener, for health and metrics.

## Get a bundle

If you have the bundle `build/shop-1.0.0.rpgapi` of the [quickstart](/docs/get-started/quickstart/), go to the next section. Otherwise install `slay400`, the generator, in a folder with the quickstart's `apis/` files:

<!-- snippet: examples/run-in-a-container/steps.sh#install-slay400 -->
```sh
curl -fsSL https://raw.githubusercontent.com/generativearchitects-ai/slay400-core/main/install.sh | sh
export PATH="$HOME/.slay400/bin:$PATH"
```

Build the bundle:

<!-- snippet: examples/run-in-a-container/steps.sh#bundle -->
```sh
slay400 init
slay400 bundle --name shop --version 1.0.0 --out build/shop-1.0.0.rpgapi
```

## Choose the version

Set the version of the image once; every command below uses it. `0.1.0-alpha.1` is an example: take a version from the [tags on Docker Hub](https://hub.docker.com/r/generativearchitects/slay400/tags).

<!-- snippet: examples/run-in-a-container/steps.sh#version -->
```sh
export SLAY400_VERSION=0.1.0-alpha.3
```

## Start it

Inside a container the gateway must listen on all addresses; the ports that you publish decide who reaches it. This writes the gateway's configuration file into `etc/`, puts the bundle into `bundles/`, and lets every user read both:

<!-- snippet: examples/run-in-a-container/steps.sh#config -->
```sh
mkdir -p etc bundles
cp build/shop-1.0.0.rpgapi bundles/shop.rpgapi
cat > etc/gateway.yaml <<'YAML'
server:
  address: 0.0.0.0
  port: 8080
management:
  address: 0.0.0.0
  port: 9090
reload:
  intervalSeconds: 2
tenants:
  acme:
    bundles: [/var/lib/slay400/bundles]
    environments:
      test: { code: T0001, backend: mock }
YAML
chmod 755 etc bundles
chmod 644 etc/gateway.yaml bundles/shop.rpgapi
```

The `chmod` lines matter. The user of the image is not your user, so it reads your files as any other user: it needs read and search permission on the folders and read permission on the files. `slay400 bundle` writes a bundle that only you can read (mode `600`), and `cp` keeps that mode. A bundle file that the gateway cannot read stops the start with GWY021, a bundle folder with GWY019.

A configuration that it cannot read stops it with GWY001. This takes the permission away, tries to start, and gives it back:

<!-- snippet: examples/run-in-a-container/steps.sh#unreadable -->
```sh
chmod 600 etc/gateway.yaml
docker run --rm --read-only --tmpfs /tmp:rw,size=300m \
  -v "$PWD/etc:/etc/slay400:ro" \
  -v "$PWD/bundles:/var/lib/slay400/bundles:ro" \
  "generativearchitects/slay400:$SLAY400_VERSION" 2>&1 || echo "exit $?"
chmod 644 etc/gateway.yaml
```

It prints:

<!-- snippet: examples/run-in-a-container/expected/unreadable.out -->
```text
gateway.yaml:1:1: error GWY001: The configuration file cannot be read
1 error, 0 warnings, 0 notes
exit 1
```

Start the gateway with a read-only root file system, a `tmpfs` at `/tmp`, both folders mounted read-only, the API port published, and the management port published to your own machine only. `--health-cmd` is explained under "Health, metrics and logs". This waits until the gateway is ready:

<!-- snippet: examples/run-in-a-container/steps.sh#start -->
```sh
docker run -d --rm --name slay400 --read-only --tmpfs /tmp:rw,size=300m \
  -v "$PWD/etc:/etc/slay400:ro" \
  -v "$PWD/bundles:/var/lib/slay400/bundles:ro" \
  -p 8080:8080 -p 127.0.0.1:9090:9090 \
  --health-cmd 'curl -fsS http://127.0.0.1:9090/health/ready' --health-interval 2s \
  "generativearchitects/slay400:$SLAY400_VERSION" > /dev/null
until curl -fs -o /dev/null http://127.0.0.1:9090/health/ready; do sleep 1; done
```

The `tmpfs` needs room for the largest set of bundles that the gateway loads at once; each bundle file is at most 132 MiB. If the container stops instead of becoming ready, `--rm` removes it with its log: end the wait with Ctrl+C, and run the same command without `-d` to read what it prints.

Call an operation:

<!-- snippet: examples/run-in-a-container/steps.sh#call -->
```sh
curl -s -w '\n' http://127.0.0.1:8080/acme/test/orders/1001/status
```

It prints:

<!-- snippet: examples/run-in-a-container/expected/call.out -->
```text
{"status":"S","deliveryDate":"2026-11-20"}
```

## Check a configuration with the image

The command `check`, in place of the default one, reads the configuration and the bundles as a start does and opens no connection to an IBM i. It exits with 0, or with 1 when it finds an error:

<!-- snippet: examples/run-in-a-container/steps.sh#check -->
```sh
docker run --rm --read-only --tmpfs /tmp:rw,size=300m \
  -v "$PWD/etc:/etc/slay400:ro" \
  -v "$PWD/bundles:/var/lib/slay400/bundles:ro" \
  "generativearchitects/slay400:$SLAY400_VERSION" check --config /etc/slay400/gateway.yaml
echo "exit $?"
```

It prints:

<!-- snippet: examples/run-in-a-container/expected/check.out -->
```text
slay400-gateway check: gateway.yaml can be served, 2 operations, 0 warnings
exit 0
```

## A new version without a restart

The gateway looks at its bundle files every `reload.intervalSeconds` and serves a new set once the files are the same at two looks in a row. This builds version 1.1.0, copies it into the folder under another name, lets others read it, and renames it over the old file:

<!-- snippet: examples/run-in-a-container/steps.sh#publish -->
```sh
slay400 bundle --name shop --version 1.1.0 --out build/shop-1.1.0.rpgapi
cp build/shop-1.1.0.rpgapi bundles/shop.rpgapi.part
chmod 644 bundles/shop.rpgapi.part
mv bundles/shop.rpgapi.part bundles/shop.rpgapi
until docker logs slay400 2>/dev/null | grep -q '"event":"reloaded"'; do sleep 1; done
docker logs slay400 2>/dev/null | grep -o '"event":"reloaded","bundles":\[[^]]*\]'
```

It prints:

<!-- snippet: examples/run-in-a-container/expected/publish.out -->
```text
apis/ITEMQTY/api.yaml:1:1: warning OVL006: Operation itemqty has no error mapping: a business error reported by the program is returned as a success
0 errors, 1 warning, 0 notes
"event":"reloaded","bundles":[{"tenant":"acme","name":"shop","version":"1.1.0"}]
```

Mount the folder, not a single file. This starts a second container, on other ports, that mounts the one file; puts version 1.0.0 in place of the file in the same way; calls both containers; and shows the version that each one served:

<!-- snippet: examples/run-in-a-container/steps.sh#single-file -->
```sh
docker run -d --rm --name slay400-file --read-only --tmpfs /tmp:rw,size=300m \
  -v "$PWD/etc:/etc/slay400:ro" \
  -v "$PWD/bundles/shop.rpgapi:/var/lib/slay400/bundles/shop.rpgapi:ro" \
  -p 8081:8080 -p 127.0.0.1:9091:9090 \
  "generativearchitects/slay400:$SLAY400_VERSION" > /dev/null
until curl -fs -o /dev/null http://127.0.0.1:9091/health/ready; do sleep 1; done
cp build/shop-1.0.0.rpgapi bundles/shop.rpgapi.part
chmod 644 bundles/shop.rpgapi.part
mv bundles/shop.rpgapi.part bundles/shop.rpgapi
sleep 10
curl -s -o /dev/null http://127.0.0.1:8080/acme/test/orders/1001/status
curl -s -o /dev/null http://127.0.0.1:8081/acme/test/orders/1001/status
sleep 1
for name in slay400 slay400-file; do
  echo "$name $(docker logs "$name" 2>/dev/null | grep -o '"bundleVersion":"[^"]*"' | tail -n 1)"
done
docker stop slay400-file > /dev/null
```

It prints:

<!-- snippet: examples/run-in-a-container/expected/single-file.out -->
```text
slay400 "bundleVersion":"1.0.0"
slay400-file "bundleVersion":"1.1.0"
```

The container that mounts the folder serves the new file. The container that mounts the file still serves the old one: the rename put another file under that name on your machine, and the mount still shows the file it was given. When we overwrote a mounted single file in place, with `cp` onto it, the gateway did take it; but a file that is written in place can be read half written, so mount the folder and rename.

Keep the file name of a bundle when you replace it. When we added the new version beside the old file under a second name, the gateway refused the set with GWY030, because two files then hold the same bundle, and went on with the old one until the old file was removed. The tutorial [Publish a new version](/docs/tutorials/publish-a-new-version/) explains the switch.

## Health, metrics and logs

The management listener answers `/health/live`, `/health/ready` and `/metrics`. In an orchestrator, use `/health/live` for liveness: it answers 200 while the gateway runs. Use `/health/ready` for readiness: it answers 200 only while the API listener accepts connections, and 503 before that and from the moment a stop begins. Do not publish the management port to the outside: it speaks plain HTTP without authentication, and only your monitoring needs it.

The image holds `curl`, so Docker can ask the gateway whether it is ready, with the `--health-cmd` of the start above. This reads the health paths, two lines of the metrics, and what Docker concluded:

<!-- snippet: examples/run-in-a-container/steps.sh#health -->
```sh
curl -s -w '\n' http://127.0.0.1:9090/health/live
curl -s -w '\n' http://127.0.0.1:9090/health/ready
curl -s http://127.0.0.1:9090/metrics | grep -E '^rpgapi_(bundle_info|ready )'
until [ "$(docker inspect -f '{{.State.Health.Status}}' slay400)" = healthy ]; do sleep 1; done
docker inspect -f '{{.State.Health.Status}}' slay400
```

It prints:

<!-- snippet: examples/run-in-a-container/expected/health.out -->
```text
{"status":"ok"}
{"status":"ok"}
rpgapi_bundle_info{tenant="acme",name="shop",version="1.0.0"} 1
rpgapi_ready 1
healthy
```

`docker logs` keeps the two streams of the gateway apart: requests and events are on standard output; warnings, errors and the records of the web server are on standard error. While the gateway runs, each line is one JSON object. This shows the start event, the last call of an operation, and who wrote to standard error:

<!-- snippet: examples/run-in-a-container/steps.sh#logs -->
```sh
docker logs slay400 2>/dev/null | grep -o '"event":"started".*'
docker logs slay400 2>/dev/null | grep -o '"tenant".*"status":[0-9]*' | tail -n 1
docker logs slay400 2>&1 >/dev/null | grep -o '"level":"[a-z]*","logger":"[^"]*"' | sort -u
```

It prints:

<!-- snippet: examples/run-in-a-container/expected/logs.out -->
```text
"event":"started","address":"0.0.0.0","port":8080,"tenants":1,"environments":1,"operations":2,"ext":"/opt/slay400/ext","jt400":"none"}
"tenant":"acme","environment":"test","operation":"ordstatus","method":"GET","route":"/orders/{orderNumber}/status","bundle":"shop","bundleVersion":"1.0.0","status":200
"level":"info","logger":"io.helidon.common.features.HelidonFeatures"
"level":"info","logger":"io.helidon.webserver.LoomServer"
"level":"info","logger":"io.helidon.webserver.ServerListener"
```

The [logs reference](/docs/reference/logs/) explains every field, and the [metrics reference](/docs/reference/metrics/) every metric.

## Stop it

`docker stop` sends `SIGTERM`. The gateway stops taking connections, lets the requests in flight finish for up to 5 seconds, and exits with code 143. The default grace period of `docker stop`, 10 seconds, is enough. With `--rm` the container is gone once it has stopped, so ask for its exit code before you stop it:

<!-- snippet: examples/run-in-a-container/steps.sh#stop -->
```sh
docker wait slay400 > exit-code.txt &
sleep 1
docker stop slay400
wait
cat exit-code.txt
```

It prints the name of the container and its exit code:

<!-- snippet: examples/run-in-a-container/expected/stop.out -->
```text
slay400
143
```

## A real IBM i

slay400 does not include JT400 (JTOpen). To reach an IBM i you download it yourself, under its own licence; this page shows how.

JT400 is the IBM Toolbox for Java, under the IBM Public License 1.0. This downloads the version that the gateway was checked with into the folder `ext/`, checks its SHA-256, and lets the user of the image read it:

<!-- snippet: examples/run-in-a-container/steps.sh#add-jt400 -->
```sh
mkdir -p ext
curl -fsSLo ext/jt400-21.0.7.jar https://repo1.maven.org/maven2/net/sf/jt400/jt400/21.0.7/jt400-21.0.7.jar
echo "d2c06bba78d20b4733a3fabc9fe6ccabac337f7298bea95c6766108fa0b420f8  ext/jt400-21.0.7.jar" | sha256sum -c -
chmod 755 ext
chmod 644 ext/jt400-21.0.7.jar
```

It prints:

<!-- snippet: examples/run-in-a-container/expected/add-jt400.out -->
```text
ext/jt400-21.0.7.jar: OK
```

The configuration of an `ibmi` environment names variables for the host, the library, the user and the password, as the [credentials guide](/docs/guides/credentials/) explains:

<!-- snippet: examples/run-in-a-container/steps.sh#ibmi-config -->
```sh
cat > etc/ibmi.yaml <<'YAML'
server:
  address: 0.0.0.0
  port: 8080
management:
  address: 0.0.0.0
  port: 9090
tenants:
  acme:
    bundles: [/var/lib/slay400/bundles]
    environments:
      prod:
        code: P0001
        backend: ibmi
        host: ${IBMI_HOST}
        libraryList: ["${IBMI_LIBRARY}"]
        credentials:
          user: ${IBMI_USER}
          password: ${IBMI_PASSWORD}
YAML
chmod 644 etc/ibmi.yaml
```

Give the container the values in a file that only you can read. Do not give a password with `-e` on the command line, which a process list shows. The `docker` command reads the file, so the user of the image needs no access to it. The values here are invented:

<!-- snippet: examples/run-in-a-container/steps.sh#env-file -->
```sh
( umask 077 && cat > ibmi.env <<'ENV'
IBMI_HOST=ibmi.example.invalid
IBMI_LIBRARY=APPLIB
IBMI_USER=APIUSER
IBMI_PASSWORD=not-a-real-password
ENV
)
```

Whoever may run `docker inspect` on the container can read these variables, so control who may use Docker on the host.

`check` opens no connection, so it works with the invented values and the `shop` bundle:

<!-- snippet: examples/run-in-a-container/steps.sh#ibmi-check -->
```sh
docker run --rm --read-only --tmpfs /tmp:rw,size=300m \
  -v "$PWD/etc:/etc/slay400:ro" \
  -v "$PWD/bundles:/var/lib/slay400/bundles:ro" \
  -v "$PWD/ext:/opt/slay400/ext:ro" \
  --env-file ibmi.env \
  "generativearchitects/slay400:$SLAY400_VERSION" check --config /etc/slay400/ibmi.yaml
```

It prints:

<!-- snippet: examples/run-in-a-container/expected/ibmi-check.out -->
```text
slay400-gateway check: ibmi.yaml can be served, 2 operations, 0 warnings
```

The rest of this section needs your IBM i. Replace the invented values in `ibmi.env` with yours. The programs of the `shop` bundle are not on your system, so serve the bundle of the tutorial [Call a program on IBM i](/docs/tutorials/call-a-program-on-ibm-i/) from a folder of its own. Replace `<your-tutorial-folder>` with the folder where you followed it:

<!-- snippet: examples/run-in-a-container/steps.sh#ibmi-bundle -->
```sh
# requires: ibmi
mkdir -p ibmi-bundles
cp '<your-tutorial-folder>/build/orders-1.0.0.rpgapi' ibmi-bundles/
chmod 755 ibmi-bundles
chmod 644 ibmi-bundles/orders-1.0.0.rpgapi
```

Start the gateway with the JT400 folder and the variables:

<!-- snippet: examples/run-in-a-container/steps.sh#ibmi-start -->
```sh
# requires: ibmi
docker run -d --rm --name slay400 --read-only --tmpfs /tmp:rw,size=300m \
  -v "$PWD/etc:/etc/slay400:ro" \
  -v "$PWD/ibmi-bundles:/var/lib/slay400/bundles:ro" \
  -v "$PWD/ext:/opt/slay400/ext:ro" \
  --env-file ibmi.env \
  -p 8080:8080 -p 127.0.0.1:9090:9090 \
  "generativearchitects/slay400:$SLAY400_VERSION" run --config /etc/slay400/ibmi.yaml > /dev/null
until curl -fs -o /dev/null http://127.0.0.1:9090/health/ready; do sleep 1; done
```

Call the program, and stop the gateway:

<!-- snippet: examples/run-in-a-container/steps.sh#ibmi-call -->
```sh
# requires: ibmi
curl -s -w '\n' http://127.0.0.1:8080/acme/prod/orders/A1
docker stop slay400
```

## TLS

To serve the APIs over HTTPS, mount the certificate and its key, readable by the user of the image, where `server.tls` of the configuration names them. The [TLS and metrics](/docs/guides/tls-and-metrics/) guide shows that configuration and how the gateway takes a renewed certificate without a restart.

## JVM options and memory

The gateway always runs with `-XX:+ExitOnOutOfMemoryError`, and the image adds `-Djava.io.tmpdir=/tmp`. `JAVA_OPTS` and `SLAY400_GATEWAY_OPTS` are yours: each adds options to these, and neither drops them. With a memory limit on the container, Java by default takes a quarter of the limit as its largest heap. This runs the gateway's `--version` with a limit of 512 MiB and prints two settings of the JVM:

<!-- snippet: examples/run-in-a-container/steps.sh#memory -->
```sh
docker run --rm --memory 512m -e SLAY400_GATEWAY_OPTS=-XX:+PrintFlagsFinal \
  "generativearchitects/slay400:$SLAY400_VERSION" --version | grep -E ' (MaxHeapSize|ExitOnOutOfMemoryError) '
```

It prints:

<!-- snippet: examples/run-in-a-container/expected/memory.out -->
```text
     bool ExitOnOutOfMemoryError                   = true                                      {product} {command line}
   size_t MaxHeapSize                              = 134217728                                 {product} {ergonomic}
```

To add options, such as a larger share of the limit for the heap, set `SLAY400_GATEWAY_OPTS` or `JAVA_OPTS`. The launcher gives Java `JAVA_OPTS` first and `SLAY400_GATEWAY_OPTS` after it:

<!-- snippet: examples/run-in-a-container/steps.sh#memory-more -->
```sh
docker run --rm --memory 512m -e SLAY400_GATEWAY_OPTS='-XX:MaxRAMPercentage=50 -XX:+PrintFlagsFinal' \
  "generativearchitects/slay400:$SLAY400_VERSION" --version | grep -E ' (MaxHeapSize|ExitOnOutOfMemoryError) '
```

It prints:

<!-- snippet: examples/run-in-a-container/expected/memory-more.out -->
```text
     bool ExitOnOutOfMemoryError                   = true                                      {product} {command line}
   size_t MaxHeapSize                              = 268435456                                 {product} {ergonomic}
```

With `JAVA_OPTS` set, Java still ends when it runs out of memory:

<!-- snippet: examples/run-in-a-container/steps.sh#java-opts -->
```sh
docker run --rm --memory 512m -e JAVA_OPTS=-XX:MaxRAMPercentage=50 -e SLAY400_GATEWAY_OPTS=-XX:+PrintFlagsFinal \
  "generativearchitects/slay400:$SLAY400_VERSION" --version | grep -E ' (MaxHeapSize|ExitOnOutOfMemoryError) '
```

It prints:

<!-- snippet: examples/run-in-a-container/expected/java-opts.out -->
```text
     bool ExitOnOutOfMemoryError                   = true                                      {product} {command line}
   size_t MaxHeapSize                              = 268435456                                 {product} {ergonomic}
```

Of two settings of one option, the later wins. To run without that behaviour, say so:

<!-- snippet: examples/run-in-a-container/steps.sh#java-opts-off -->
```sh
docker run --rm --memory 512m -e JAVA_OPTS=-XX:-ExitOnOutOfMemoryError -e SLAY400_GATEWAY_OPTS=-XX:+PrintFlagsFinal \
  "generativearchitects/slay400:$SLAY400_VERSION" --version | grep -E ' (MaxHeapSize|ExitOnOutOfMemoryError) '
```

It prints:

<!-- snippet: examples/run-in-a-container/expected/java-opts-off.out -->
```text
     bool ExitOnOutOfMemoryError                   = false                                     {product} {command line}
   size_t MaxHeapSize                              = 134217728                                 {product} {ergonomic}
```

The heap is visible in the metrics: `jvm_memory_used_bytes` and `jvm_memory_max_bytes` with `area="heap"` give what is used and the largest it can grow to (see the [metrics reference](/docs/reference/metrics/)), so a heap that fills up can be seen before the process ends.

What is written to the `tmpfs` counts against the memory limit of the container, so size the limit for the heap and the `tmpfs` together. When we ran the image with `--memory 128m --memory-swap 128m` and wrote 200 MiB into `/tmp`, the writing process was killed. With the mock and the `shop` bundle, the gateway started and answered a call under `--memory 64m`; measure with your own bundles and load.

## Where to look next

- [Serve with a mock](/docs/get-started/serve-with-a-mock/): the same steps without a container.
- [Show your APIs to developers](/docs/guides/api-descriptions/): the gateway in the container also answers at `/acme/test/openapi` on port 8080, with the APIs it serves.
- A viewer for the APIs, dashboards for the metrics and a place for the logs, beside the gateway, as examples for evaluation: [See your APIs in a viewer](/docs/guides/see-your-apis-in-a-viewer/), [Dashboards for the metrics](/docs/guides/dashboards-for-the-metrics/), [Collect and search the logs](/docs/guides/collect-and-search-the-logs/).
- References: [configuration](/docs/reference/configuration/), [URLs and routes](/docs/reference/urls-and-routes/), [errors](/docs/reference/errors/), [logs](/docs/reference/logs/).

To clean up, delete the folders `etc`, `bundles`, `build`, `ext` and `ibmi-bundles` and the files `exit-code.txt` and `ibmi.env`.
