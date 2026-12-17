#!/bin/sh
# Show your APIs to developers: what a running gateway says about the APIs it serves, with the shop bundle and the mock. No IBM i.
set -eu

# region: install-slay400
curl -fsSL https://raw.githubusercontent.com/generativearchitects-ai/slay400-core/main/install.sh | sh
export PATH="$HOME/.slay400/bin:$PATH"
# endregion

# region: install-gateway
curl -fsSL https://raw.githubusercontent.com/generativearchitects-ai/slay400/main/install.sh | sh
export PATH="$HOME/.slay400-gateway/bin:$PATH"
# endregion

# region: bundle
slay400 init
slay400 bundle --name shop --version 1.0.0 --out build/shop-1.0.0.rpgapi
# endregion

# region: config
cat > config.yaml <<'YAML'
tenants:
  acme:
    bundles: [./build/shop-1.0.0.rpgapi]
    environments:
      test: { code: T0001, backend: mock }
YAML
# endregion

# region: start
slay400-gateway run --config config.yaml > gateway.log 2>&1 &
gateway=$!
until curl -fs -o /dev/null http://127.0.0.1:8080/health/ready; do sleep 1; done
# endregion

# region: listing
curl -s http://127.0.0.1:8080/acme/test/openapi
# endregion

# region: operations
curl -s http://127.0.0.1:8080/acme/test/openapi | grep '"path"'
# endregion

# region: listing-html
curl -s -H 'Accept: text/html' http://127.0.0.1:8080/acme/test/openapi
# endregion

# region: document
curl -s -o ordstatus.yaml http://127.0.0.1:8080/acme/test/openapi/shop/ordstatus.yaml
head -n 8 ordstatus.yaml
# endregion

# region: unchanged
curl -s -o /dev/null -w '%{http_code}\n' http://127.0.0.1:8080/acme/test/openapi/shop/ordstatus.yaml
tag=$(curl -sI http://127.0.0.1:8080/acme/test/openapi/shop/ordstatus.yaml | tr -d '\r' | sed -n 's/^[Ee][Tt]ag: //p')
curl -s -o /dev/null -w '%{http_code}\n' -H "If-None-Match: $tag" http://127.0.0.1:8080/acme/test/openapi/shop/ordstatus.yaml
# endregion

# region: no-cors
curl -si -H 'Origin: https://viewer.example' http://127.0.0.1:8080/acme/test/openapi | grep -ci '^access-control-' || true
# endregion

# region: hide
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
# endregion

# region: stop
kill "$gateway"
# endregion
