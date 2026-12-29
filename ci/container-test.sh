#!/usr/bin/env bash
# The CI test of the gateway image (kickoff 08, Part B; kickoff 10). It needs the image built as $IMAGE (default gateway:ci)
# and runs it like an operator would: read-only, as its own user, with a small tmpfs, the shop fixture mounted. It runs it
# twice. First with mock environments only and no folder mounted for the operator's libraries: an operation and the health
# paths, the bundle replaced and the new version served, SIGTERM and the exit code. Then with a stub of JTOpen's entry class
# mounted at /opt/slay400/ext, to see the gateway find it and name its version. Nothing is pushed anywhere. It prints the
# figures the pull request reports: the size of the image and how long the stop took.
set -euo pipefail

IMAGE=${IMAGE:-gateway:ci}
NAME=gateway-ci-$$
WORK=$(mktemp -d)
API=127.0.0.1:18080
MANAGEMENT=127.0.0.1:19090

cleanup() {
  docker rm -f "$NAME" >/dev/null 2>&1 || true
}
trap cleanup EXIT

fail() {
  echo "FAILED: $*" >&2
  docker logs "$NAME" 2>&1 | tail -n 50 >&2 || true
  exit 1
}

wait_ready() {
  for _ in $(seq 1 60); do
    if curl -fsS "http://$MANAGEMENT/health/ready" >/dev/null 2>&1; then return 0; fi
    sleep 0.5
  done
  fail "not ready on the management listener"
}

echo "== Two versions of the shop bundle"
./mvnw -B -q -f fixtures/shop/pom.xml package -Dpcml.attach=false -Dpcml.bundleFile="$WORK/shop-1.0.0.rpgapi"
./mvnw -B -q -f fixtures/shop/pom.xml package -Dpcml.attach=false -Dpcml.bundleVersion=1.1.0 -Dpcml.bundleFile="$WORK/shop-1.1.0.rpgapi"
mkdir -p "$WORK/etc" "$WORK/bundles"
cp "$WORK/shop-1.0.0.rpgapi" "$WORK/bundles/shop.rpgapi"
cat > "$WORK/etc/gateway.yaml" <<'YAML'
server: { address: 0.0.0.0, port: 8080 }
management: { address: 0.0.0.0, port: 9090 }
reload: { intervalSeconds: 1 }
tenants:
  acme:
    bundles: [/var/lib/slay400/bundles]
    environments:
      test: { code: T0001, backend: mock }
YAML

echo "== A stub of JTOpen's entry class, for the second run"
mkdir -p "$WORK/stub/src/com/ibm/as400/access" "$WORK/stub/classes/META-INF/maven/net.sf.jt400/jt400" "$WORK/ext"
printf 'package com.ibm.as400.access;\n\n/** A stub of the entry class of JTOpen, for the test of the image only. */\npublic class AS400 {\n}\n' \
  > "$WORK/stub/src/com/ibm/as400/access/AS400.java"
javac -d "$WORK/stub/classes" "$WORK/stub/src/com/ibm/as400/access/AS400.java"
printf 'groupId=net.sf.jt400\nartifactId=jt400\nversion=0.0.0-stub\n' > "$WORK/stub/classes/META-INF/maven/net.sf.jt400/jt400/pom.properties"
jar --create --file "$WORK/ext/jtopen-stub.jar" -C "$WORK/stub/classes" .
# The user of the image (10001) reads the mounted files.
chmod -R a+rX "$WORK"

echo "== The image"
SIZE=$(docker image inspect -f '{{.Size}}' "$IMAGE")
echo "Image size: $SIZE bytes ($((SIZE / 1024 / 1024)) MiB)"
[ "$(docker image inspect -f '{{.Config.User}}' "$IMAGE")" = "10001:10001" ] || fail "the image does not run as 10001:10001"
docker image inspect -f '{{index .Config.Labels "org.opencontainers.image.revision"}} {{index .Config.Labels "org.opencontainers.image.source"}}' "$IMAGE"
docker image inspect -f 'Entry point {{json .Config.Entrypoint}}, command {{json .Config.Cmd}}' "$IMAGE"
# The description of the image is the notice of decision 149, word for word.
# The backticks are part of the wording, not a command.
# shellcheck disable=SC2016
NOTICE='This distribution does not contain JT400 (JTOpen, the IBM Toolbox for Java). The `ibmi` backend needs it at run time. Operators obtain it themselves, under its own licence, the IBM Public License 1.0; the documentation explains how to download and add it.'
[ "$(docker image inspect -f '{{index .Config.Labels "org.opencontainers.image.description"}}' "$IMAGE")" = "$NOTICE" ] || fail "the description of the image is not the notice of decision 149"
for file in LICENSE THIRD-PARTY-NOTICES.md bom.json VERSION bin/slay400-gateway lib/gateway.jar lib/ext/README; do
  docker run --rm --read-only --entrypoint /bin/sh "$IMAGE" -c "test -s /opt/slay400/$file" || fail "the image has no /opt/slay400/$file"
done
docker run --rm --read-only "$IMAGE" --version | grep '^slay400-gateway ' >/dev/null || fail "no version from the launcher"

echo "== Without a configuration it stops with the diagnostic of a missing file"
set +e
OUT=$(docker run --rm --read-only --tmpfs /tmp:rw,size=16m "$IMAGE" 2>&1)
CODE=$?
set -e
echo "$OUT" | tail -n 3
[ "$CODE" -eq 1 ] || fail "exit code $CODE without a configuration, not 1"
echo "$OUT" | grep "GWY001" >/dev/null || fail "no GWY001 without a configuration"

echo "== check, without listening"
docker run --rm --read-only --tmpfs /tmp:rw,size=64m -v "$WORK/etc:/etc/slay400:ro" -v "$WORK/bundles:/var/lib/slay400/bundles:ro" \
  "$IMAGE" check --config /etc/slay400/gateway.yaml | tee "$WORK/check.out"
grep -q "can be served" "$WORK/check.out" || fail "check did not pass"

echo "== Run 1: mock only, no folder for the operator's libraries"
docker run -d --name "$NAME" --read-only --tmpfs /tmp:rw,size=64m \
  -v "$WORK/etc:/etc/slay400:ro" -v "$WORK/bundles:/var/lib/slay400/bundles:ro" \
  -p "$API:8080" -p "$MANAGEMENT:9090" "$IMAGE" >/dev/null
wait_ready
docker logs "$NAME" 2>&1 | grep '"event":"started"'
docker logs "$NAME" 2>&1 | grep '"ext":"/opt/slay400/ext","jt400":"none"' >/dev/null || fail "the start line does not say that there is no JTOpen"

BODY=$(curl -fsS "http://$API/acme/test/orders/1001/status")
echo "$BODY"
echo "$BODY" | grep '"status":"S"' >/dev/null || fail "unexpected answer: $BODY"
[ "$(curl -s -o /dev/null -w '%{http_code}' "http://$API/health/live")" = "200" ] || fail "no health on the API listener"
[ "$(curl -s -o /dev/null -w '%{http_code}' "http://$MANAGEMENT/acme/test/orders/1001/status")" = "404" ] || fail "an operation on the management listener"
# The access line is written once the answer is sent: wait for it, briefly.
LOGGED=no
for _ in $(seq 1 20); do
  if docker logs "$NAME" 2>&1 | grep '"bundleVersion":"1.0.0"' >/dev/null; then LOGGED=yes; break; fi
  sleep 0.25
done
[ "$LOGGED" = yes ] || fail "the first answer was not served by 1.0.0"

echo "== The bundle replaced, the new version served"
cp "$WORK/shop-1.1.0.rpgapi" "$WORK/bundles/shop.rpgapi.part"
mv "$WORK/bundles/shop.rpgapi.part" "$WORK/bundles/shop.rpgapi"
SERVED=no
for _ in $(seq 1 60); do
  curl -fsS -o /dev/null "http://$API/acme/test/orders/1001/status" || fail "a request failed during the reload"
  if docker logs "$NAME" 2>&1 | grep '"bundleVersion":"1.1.0"' >/dev/null; then SERVED=yes; break; fi
  sleep 0.5
done
[ "$SERVED" = yes ] || fail "version 1.1.0 is not served"
docker logs "$NAME" 2>&1 | grep '"event":"reloaded"'

echo "== /metrics, scraped once from the running container (kickoff 11, Part B)"
METRICS=$(curl -fsS -D "$WORK/metrics.head" "http://$MANAGEMENT/metrics") || fail "no /metrics on the management listener"
echo "$METRICS"
tr -d '\r' < "$WORK/metrics.head" | grep -i '^content-type: text/plain; version=0.0.4$' >/dev/null || fail "/metrics is not text/plain; version=0.0.4"
echo "$METRICS" | grep '^rpgapi_ready 1$' >/dev/null || fail "/metrics does not say ready"
echo "$METRICS" | grep '^rpgapi_bundle_info{tenant="acme",name="shop",version="1.1.0"} 1$' >/dev/null || fail "/metrics does not name the bundle served"
echo "$METRICS" | grep '^rpgapi_reloads_total{outcome="switched"} 1$' >/dev/null || fail "/metrics does not count the reload"
# Which gateway runs, since when, and the process and the JVM (gateway kickoff 19). The revision is the commit the job built from
# when it is told (GITHUB_SHA), otherwise only that one is written.
echo "$METRICS" | grep '^rpgapi_build_info{version="[^"]\+",revision="[^"]\+"} 1$' >/dev/null || fail "/metrics does not say which gateway runs"
if [ -n "${GITHUB_SHA:-}" ]; then
  echo "$METRICS" | grep "^rpgapi_build_info{version=\"[^\"]\+\",revision=\"$GITHUB_SHA\"} 1\$" >/dev/null || fail "rpgapi_build_info does not carry the commit the image was built from"
fi
for name in rpgapi_start_time_seconds process_start_time_seconds process_cpu_seconds_total process_open_fds process_max_fds     jvm_threads_current jvm_threads_daemon; do
  echo "$METRICS" | grep "^$name [0-9]" >/dev/null || fail "/metrics has no $name"
done
for line in 'jvm_memory_used_bytes{area="heap"}' 'jvm_memory_committed_bytes{area="nonheap"}' 'jvm_memory_max_bytes{area="heap"}'     'rpgapi_operations{tenant="acme"}' 'rpgapi_last_reload_timestamp_seconds{outcome="switched"}' 'rpgapi_last_reload_duration_seconds{outcome="switched"}'; do
  echo "$METRICS" | grep -F "$line " >/dev/null || fail "/metrics has no $line"
done
echo "$METRICS" | grep '^jvm_gc_collection_seconds_count{gc="[^"]\+"} [0-9]' >/dev/null || fail "/metrics has no garbage collector"
echo "$METRICS" | grep -E ' -1$' >/dev/null && fail "/metrics writes -1 for a value the system does not give"
[ "$(curl -s -o /dev/null -w '%{http_code}' "http://$API/metrics")" = "404" ] || fail "/metrics on the API listener"

echo "== SIGTERM"
STARTED=$(date +%s%N)
docker stop --time 10 "$NAME" >/dev/null
STOPPED=$(date +%s%N)
CODE=$(docker inspect -f '{{.State.ExitCode}}' "$NAME")
echo "Stopped in $(( (STOPPED - STARTED) / 1000000 )) ms, exit code $CODE"
docker logs "$NAME" 2>&1 | grep '"event":"stopped"' >/dev/null || fail "the gateway did not report that it stopped"
# A JVM that ends on SIGTERM through its shutdown hooks exits with 128 + 15.
[ "$CODE" -eq 143 ] || fail "exit code $CODE after SIGTERM, not 143"
# Every line the running gateway wrote, on either stream, is one JSON object (kickoff 11, A2): this is where a missing service
# file of the gateway's logging provider would show, as a line of Helidon's text.
docker logs "$NAME" > "$WORK/run1.out" 2> "$WORK/run1.err"
python3 - "$WORK/run1.out" "$WORK/run1.err" <<'PYTHON' || fail "a line of the container's log is not one JSON object"
import json, sys
bad = 0
for name in sys.argv[1:]:
    with open(name, encoding="utf-8") as f:
        for number, line in enumerate(f, 1):
            try:
                if not isinstance(json.loads(line), dict):
                    raise ValueError("not an object")
            except ValueError:
                bad += 1
                print(f"{name}:{number}: {line.rstrip()[:200]}")
print(f"{bad} line(s) that are not one JSON object")
sys.exit(1 if bad else 0)
PYTHON
docker rm "$NAME" >/dev/null

echo "== Run 2: a stub of JTOpen mounted at /opt/slay400/ext"
docker run -d --name "$NAME" --read-only --tmpfs /tmp:rw,size=64m \
  -v "$WORK/etc:/etc/slay400:ro" -v "$WORK/bundles:/var/lib/slay400/bundles:ro" -v "$WORK/ext:/opt/slay400/ext:ro" \
  -p "$API:8080" -p "$MANAGEMENT:9090" "$IMAGE" >/dev/null
wait_ready
docker logs "$NAME" 2>&1 | grep '"event":"started"'
docker logs "$NAME" 2>&1 | grep '"jt400":"0.0.0-stub"' >/dev/null || fail "the start line does not name the JTOpen found"
docker logs "$NAME" 2>&1 | grep 'GWY028' >/dev/null || fail "no warning for a version that has not been verified"
curl -fsS -o /dev/null "http://$API/acme/test/orders/1001/status" || fail "the mock does not answer with JTOpen mounted"
docker stop --time 10 "$NAME" >/dev/null
[ "$(docker inspect -f '{{.State.ExitCode}}' "$NAME")" -eq 143 ] || fail "the second run did not stop with 143"
docker rm "$NAME" >/dev/null
echo "== Run 3: the operator's JVM options add to the image's own, read from the running process (kickoff 15)"
docker run -d --name "$NAME" --read-only --tmpfs /tmp:rw,size=64m   -v "$WORK/etc:/etc/slay400:ro" -v "$WORK/bundles:/var/lib/slay400/bundles:ro" -p "$API:8080" -p "$MANAGEMENT:9090"   -e JAVA_OPTS=-Dci.java.opts=harmless -e SLAY400_GATEWAY_OPTS=-Dci.gateway.opts=harmless "$IMAGE" >/dev/null
wait_ready
# Java is process 1 (the launcher execs it), so its command line is what runs.
COMMAND_LINE=$(docker exec "$NAME" cat /proc/1/cmdline | tr '\0' ' ')
echo "$COMMAND_LINE"
for option in -XX:+ExitOnOutOfMemoryError -Djava.io.tmpdir=/tmp -Dci.java.opts=harmless -Dci.gateway.opts=harmless; do
  echo " $COMMAND_LINE" | grep -F -- " $option " >/dev/null || fail "the running JVM does not have $option"
done
docker stop --time 10 "$NAME" >/dev/null
[ "$(docker inspect -f '{{.State.ExitCode}}' "$NAME")" -eq 143 ] || fail "the third run did not stop with 143"
docker rm "$NAME" >/dev/null
echo "Container test passed"
