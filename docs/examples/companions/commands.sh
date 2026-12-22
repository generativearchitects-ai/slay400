#!/bin/sh
# The commands of the three guides on the companions ("See your APIs in a viewer", "Dashboards for the metrics", "Collect and
# search the logs"), in named regions, for the files of companions/. This file is not named steps.sh on purpose: the docs job
# does not run it, because it pulls images and the registry is closed there. The job `companions` runs these same regions
# with ci/companions-test.sh (gateway kickoff 18), so that the guides and the job cannot drift apart; it replaces only the
# regions version and password, which are the reader's, and get-files, which fetches the repository it is already in.

# region: get-files
git clone --depth 1 https://github.com/generativearchitects-ai/slay400.git
cd slay400/companions
# endregion

# region: version
export SLAY400_VERSION=0.1.0-alpha.3
# endregion

# region: password
read -rs -p 'A password for Grafana: ' GRAFANA_ADMIN_PASSWORD; echo
export GRAFANA_ADMIN_PASSWORD
# endregion

# region: bundle
mkdir -p bundles
cp ../build/shop-1.0.0.rpgapi bundles/shop.rpgapi
chmod 755 bundles
chmod 644 bundles/shop.rpgapi
# endregion

# region: apis-start
docker compose --profile apis up -d --wait
# endregion

# region: apis-call
curl -s http://127.0.0.1:8080/acme/test/openapi | grep '"document"'
curl -s http://127.0.0.1:8080/acme/test/openapi/shop/ordstatus.yaml | head -n 6
curl -s -w '\n' http://127.0.0.1:8080/acme/test/orders/1001/status
# endregion

# region: apis-stop
docker compose --profile apis down
# endregion

# region: metrics-start
docker compose --profile metrics up -d --wait
# endregion

# region: metrics-calls
for i in 1 2 3 4 5 6 7 8 9 10; do
  curl -s -o /dev/null http://127.0.0.1:8080/acme/test/orders/1001/status
done
# endregion

# region: metrics-query
curl -s -G http://127.0.0.1:9091/api/v1/query --data-urlencode 'query=sum(rpgapi_requests_total)'
# endregion

# region: metrics-stop
docker compose --profile metrics down -v
# endregion

# region: logs-start
docker compose --profile logs up -d --wait
# endregion

# region: logs-call
curl -s -o /dev/null -H 'X-Correlation-Id: companions-guide-1' http://127.0.0.1:8080/acme/test/orders/1001/status
# endregion

# region: logs-query
curl -s -G http://127.0.0.1:3100/loki/api/v1/query_range \
  --data-urlencode 'query={service="gateway"} | json | correlationId="companions-guide-1"'
# endregion

# region: logs-stop
docker compose --profile logs down -v
# endregion

# region: both-start
docker compose --profile apis --profile metrics --profile logs up -d --wait
# endregion
