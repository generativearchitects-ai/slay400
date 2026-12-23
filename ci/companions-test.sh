#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
# The job `companions` (gateway kickoff 18): starts one profile of companions/compose.yaml with the commands of the guides
# (the regions of docs/examples/companions/commands.sh, printed by ci/companions_steps.py) against the gateway image built
# from this commit, checks it from the outside, stops it and checks that nothing is left. It waits for conditions, never for a
# fixed time (each wait has a limit, and fails with what it waited for). It pulls the pinned images of the Compose file and
# nothing else, logs in nowhere and pushes nothing.
#
# Usage: ci/companions-test.sh apis|metrics|logs
# Needs: SLAY400_VERSION, the tag of the image built from the commit (the Compose file takes it from the environment, as a
# reader's does); GRAFANA_ADMIN_PASSWORD, made by the job; the bundle in build/shop-1.0.0.rpgapi, which the region "bundle" copies.
# Needs docker compose, curl and jq.
set -euo pipefail

profile=${1:?usage: companions-test.sh apis|metrics|logs}
case "$profile" in apis | metrics | logs) ;; *) echo "unknown profile: $profile" >&2; exit 2 ;; esac
: "${SLAY400_VERSION:?set SLAY400_VERSION to the tag of the image built from this commit}"
: "${GRAFANA_ADMIN_PASSWORD:?set GRAFANA_ADMIN_PASSWORD}"
export SLAY400_VERSION GRAFANA_ADMIN_PASSWORD

root="$(cd "$(dirname "$0")/.." && pwd)"
cd "$root/companions"
project=slay400-companions
limit=${COMPANIONS_WAIT_SECONDS:-180}
api=http://127.0.0.1:8080
prometheus=http://127.0.0.1:9091
grafana=http://127.0.0.1:3000
loki=http://127.0.0.1:3100

# The commands of a region of the guides, run as the reader runs them.
region() { bash -ec "$(python3 "$root/ci/companions_steps.py" "$@")"; }

fail() {
  echo "FAILED ($profile): $*" >&2
  docker compose --profile apis --profile metrics --profile logs ps -a >&2 || true
  docker compose --profile apis --profile metrics --profile logs logs --no-color --tail 60 >&2 || true
  exit 1
}

# wait_for "what" command...: until the command succeeds, at most $limit seconds.
wait_for() {
  local what=$1 deadline=$((SECONDS + limit))
  shift
  until "$@" >/dev/null 2>&1; do
    [ "$SECONDS" -lt "$deadline" ] || fail "waited ${limit}s for: $what"
    sleep 1
  done
}

down() {
  docker compose --profile apis --profile metrics --profile logs down -v --remove-orphans >/dev/null 2>&1 || true
}
trap down EXIT

started=$SECONDS
echo "== $profile: the bundle and the start, as the guide has them"
region bundle
region "$profile-start" || fail "the start of the profile did not complete"

echo "== Only the local address is published"
published="$(docker ps --filter "label=com.docker.compose.project=$project" --format '{{.Names}} {{.Ports}}')"
echo "$published"
if printf '%s\n' "$published" | grep -E '0\.0\.0\.0:|\[::\]:|(^|[ ,]):::[0-9]'; then
  fail "a port is published on more than the local address"
fi
printf '%s\n' "$published" | grep -q '127\.0\.0\.1:' || fail "no port is published on 127.0.0.1"
# The management port of the gateway is on the Compose network only.
if curl -s -m 3 -o /dev/null http://127.0.0.1:9090/metrics; then fail "the management port of the gateway is reachable from the host"; fi
if curl -s -m 3 -o /dev/null http://127.0.0.1:8081/health/ready; then fail "the API port of the gateway is reachable from the host"; fi

# The expressions of a dashboard (its panels' queries), one per line.
expressions() { jq -r '.panels[].targets[].expr' "grafana/dashboards/$1.json"; }
grafana_get() { curl -fsS -u "admin:$GRAFANA_ADMIN_PASSWORD" "$grafana$1"; }

# Conditions to wait for, as functions: they run in this shell.
viewer_answers() { curl -fs "$api/" | grep -q 'Swagger UI'; }
target_is_up() {
  curl -fs "$prometheus/api/v1/targets" |
    jq -e '.data.activeTargets | map(select(.labels.job == "slay400-gateway" and .health == "up")) | length == 1'
}
metric_has_the_calls() {
  curl -fs -G "$prometheus/api/v1/query" --data-urlencode 'query=sum(rpgapi_requests_total)' |
    jq -e '.data.result[0].value[1] | tonumber >= 10'
}
# The call is made again at each look: Alloy finds the container of the gateway some seconds after it starts, and a line
# written before that is not read; the correlation id is the same, so one line is enough.
loki_has_the_call() {
  region logs-call
  curl -fs -G "$loki/loki/api/v1/query_range" --data-urlencode 'query={service="gateway"} | json | correlationId="companions-guide-1"' |
    jq -e '[.data.result[].values[][1]] | map(select(contains("companions-guide-1") and contains("\"tenant\":\"acme\""))) | length >= 1'
}
loki_is_ready() { curl -fs "$loki/ready"; }
grafana_is_up() { curl -fs "$grafana/api/health" | jq -e '.database == "ok"'; }
datasource_is_healthy() { grafana_get "/api/datasources/uid/$1/health" | jq -e '.status == "OK"'; }

case "$profile" in
  apis)
    echo "== The viewer answers, and lists the documents"
    wait_for "the viewer's page" viewer_answers
    curl -fs "$api/swagger-initializer.js" | grep -q 'ordstatus.yaml' || fail "the viewer does not list the documents"
    echo "== Through the proxy: the listing, one document, one call"
    out="$(region apis-call)"
    echo "$out"
    printf '%s\n' "$out" | grep -q '"document": "/acme/test/openapi/shop/ordstatus.yaml"' || fail "the listing does not name the document"
    printf '%s\n' "$out" | grep -q '^openapi: "3.1.0"' || fail "the document did not come through the proxy"
    printf '%s\n' "$out" | grep -q '{"status":"S","deliveryDate":"2026-11-20"}' || fail "the call did not return the mock's answer"
    curl -fs "$api/acme/test/openapi/shop/ordstatus.yaml" | grep -q 'url: "/acme/test"' || fail "the document does not name a relative server"
    ;;
  metrics)
    region metrics-calls
    echo "== Prometheus reports the gateway's target as up"
    wait_for "the target of the gateway to be up" target_is_up
    echo "== A query for a gateway metric returns a value after the calls"
    wait_for "rpgapi_requests_total to hold the calls" metric_has_the_calls
    region metrics-query | jq -e '.status == "success"' >/dev/null || fail "the query of the guide failed"
    echo "== Every expression of the dashboard is a valid query"
    while IFS= read -r expr; do
      curl -fsS -G "$prometheus/api/v1/query" --data-urlencode "query=$expr" | jq -e '.status == "success"' >/dev/null || fail "Prometheus refused: $expr"
    done < <(expressions gateway-metrics)
    ;;
  logs)
    echo "== Loki is ready"
    wait_for "Loki to be ready" loki_is_ready
    echo "== One call, and its line in Loki, found by the correlation id"
    wait_for "Loki to return the line of the call" loki_has_the_call
    region logs-query | jq -e '.status == "success"' >/dev/null || fail "the query of the guide failed"
    echo "== Every expression of the dashboard is a valid query"
    while IFS= read -r expr; do
      expr=${expr//\$\{correlationId\}/}
      curl -fsS -G "$loki/loki/api/v1/query_range" --data-urlencode "query=$expr" --data-urlencode "step=60" | jq -e '.status == "success"' >/dev/null || fail "Loki refused: $expr"
    done < <(expressions gateway-logs)
    ;;
esac

if [ "$profile" != apis ]; then
  echo "== Grafana answers, holds the dashboard and its data source, and asks for the password"
  wait_for "Grafana" grafana_is_up
  [ "$(curl -s -o /dev/null -w '%{http_code}' "$grafana/api/search")" = 401 ] || fail "Grafana answers without a password"
  [ "$(curl -s -o /dev/null -w '%{http_code}' -u "admin:not-the-password" "$grafana/api/search")" = 401 ] || fail "Grafana accepts another password"
  if [ "$profile" = metrics ]; then dashboard=slay400-gateway-metrics datasource=prometheus; else dashboard=slay400-gateway-logs datasource=loki; fi
  grafana_get "/api/search?query=slay400" | jq -e --arg uid "$dashboard" 'map(select(.uid == $uid)) | length == 1' >/dev/null || fail "Grafana does not hold the dashboard $dashboard"
  wait_for "the data source $datasource to be healthy" datasource_is_healthy "$datasource"
fi

echo "== Stop, and nothing is left"
region "$profile-stop"
left="$(docker ps -aq --filter "label=com.docker.compose.project=$project")"
[ -z "$left" ] || fail "containers are left: $left"
trap - EXIT
echo "OK: $profile in $((SECONDS - started)) seconds"
