#!/bin/sh
# Run in a container: the quickstart's bundle served by the gateway's image, with the mock. The regions marked
# "requires: ibmi" need a real IBM i.
set -eu
# Nothing of this example stays running when a step fails.
trap 'docker rm -f slay400 slay400-file >/dev/null 2>&1 || true' EXIT

# region: install-slay400
curl -fsSL https://raw.githubusercontent.com/generativearchitects-ai/slay400-core/main/install.sh | sh
export PATH="$HOME/.slay400/bin:$PATH"
# endregion

# region: bundle
slay400 init
slay400 bundle --name shop --version 1.0.0 --out build/shop-1.0.0.rpgapi
# endregion

# region: version
export SLAY400_VERSION=0.1.0-alpha.1
# endregion

# region: config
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
# endregion

# region: unreadable
chmod 600 etc/gateway.yaml
docker run --rm --read-only --tmpfs /tmp:rw,size=300m \
  -v "$PWD/etc:/etc/slay400:ro" \
  -v "$PWD/bundles:/var/lib/slay400/bundles:ro" \
  "generativearchitects/slay400:$SLAY400_VERSION" 2>&1 || echo "exit $?"
chmod 644 etc/gateway.yaml
# endregion

# region: start
docker run -d --rm --name slay400 --read-only --tmpfs /tmp:rw,size=300m \
  -v "$PWD/etc:/etc/slay400:ro" \
  -v "$PWD/bundles:/var/lib/slay400/bundles:ro" \
  -p 8080:8080 -p 127.0.0.1:9090:9090 \
  --health-cmd 'curl -fsS http://127.0.0.1:9090/health/ready' --health-interval 2s \
  "generativearchitects/slay400:$SLAY400_VERSION" > /dev/null
until curl -fs -o /dev/null http://127.0.0.1:9090/health/ready; do sleep 1; done
# endregion

# region: call
curl -s -w '\n' http://127.0.0.1:8080/acme/test/orders/1001/status
# endregion

# region: check
docker run --rm --read-only --tmpfs /tmp:rw,size=300m \
  -v "$PWD/etc:/etc/slay400:ro" \
  -v "$PWD/bundles:/var/lib/slay400/bundles:ro" \
  "generativearchitects/slay400:$SLAY400_VERSION" check --config /etc/slay400/gateway.yaml
echo "exit $?"
# endregion

# region: publish
slay400 bundle --name shop --version 1.1.0 --out build/shop-1.1.0.rpgapi
cp build/shop-1.1.0.rpgapi bundles/shop.rpgapi.part
chmod 644 bundles/shop.rpgapi.part
mv bundles/shop.rpgapi.part bundles/shop.rpgapi
until docker logs slay400 2>/dev/null | grep -q '"event":"reloaded"'; do sleep 1; done
docker logs slay400 2>/dev/null | grep -o '"event":"reloaded","bundles":\[[^]]*\]'
# endregion

# region: single-file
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
# endregion

# region: health
curl -s -w '\n' http://127.0.0.1:9090/health/live
curl -s -w '\n' http://127.0.0.1:9090/health/ready
curl -s http://127.0.0.1:9090/metrics | grep -E '^rpgapi_(bundle_info|ready )'
until [ "$(docker inspect -f '{{.State.Health.Status}}' slay400)" = healthy ]; do sleep 1; done
docker inspect -f '{{.State.Health.Status}}' slay400
# endregion

# region: logs
docker logs slay400 2>/dev/null | grep -o '"event":"started".*'
docker logs slay400 2>/dev/null | grep -o '"tenant".*"status":[0-9]*' | tail -n 1
docker logs slay400 2>&1 >/dev/null | grep -o '"level":"[a-z]*","logger":"[^"]*"' | sort -u
# endregion

# region: stop
docker wait slay400 > exit-code.txt &
sleep 1
docker stop slay400
wait
cat exit-code.txt
# endregion

# region: add-jt400
mkdir -p ext
curl -fsSLo ext/jt400-21.0.7.jar https://repo1.maven.org/maven2/net/sf/jt400/jt400/21.0.7/jt400-21.0.7.jar
echo "d2c06bba78d20b4733a3fabc9fe6ccabac337f7298bea95c6766108fa0b420f8  ext/jt400-21.0.7.jar" | sha256sum -c -
chmod 755 ext
chmod 644 ext/jt400-21.0.7.jar
# endregion

# region: ibmi-config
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
# endregion

# region: env-file
( umask 077 && cat > ibmi.env <<'ENV'
IBMI_HOST=ibmi.example.invalid
IBMI_LIBRARY=APPLIB
IBMI_USER=APIUSER
IBMI_PASSWORD=not-a-real-password
ENV
)
# endregion

# region: ibmi-check
docker run --rm --read-only --tmpfs /tmp:rw,size=300m \
  -v "$PWD/etc:/etc/slay400:ro" \
  -v "$PWD/bundles:/var/lib/slay400/bundles:ro" \
  -v "$PWD/ext:/opt/slay400/ext:ro" \
  --env-file ibmi.env \
  "generativearchitects/slay400:$SLAY400_VERSION" check --config /etc/slay400/ibmi.yaml
# endregion

# region: ibmi-bundle
# requires: ibmi
mkdir -p ibmi-bundles
cp '<your-tutorial-folder>/build/orders-1.0.0.rpgapi' ibmi-bundles/
chmod 755 ibmi-bundles
chmod 644 ibmi-bundles/orders-1.0.0.rpgapi
# endregion

# region: ibmi-start
# requires: ibmi
docker run -d --rm --name slay400 --read-only --tmpfs /tmp:rw,size=300m \
  -v "$PWD/etc:/etc/slay400:ro" \
  -v "$PWD/ibmi-bundles:/var/lib/slay400/bundles:ro" \
  -v "$PWD/ext:/opt/slay400/ext:ro" \
  --env-file ibmi.env \
  -p 8080:8080 -p 127.0.0.1:9090:9090 \
  "generativearchitects/slay400:$SLAY400_VERSION" run --config /etc/slay400/ibmi.yaml > /dev/null
until curl -fs -o /dev/null http://127.0.0.1:9090/health/ready; do sleep 1; done
# endregion

# region: ibmi-call
# requires: ibmi
curl -s -w '\n' http://127.0.0.1:8080/acme/prod/orders/A1
docker stop slay400
# endregion

# region: memory
docker run --rm --memory 512m -e SLAY400_GATEWAY_OPTS=-XX:+PrintFlagsFinal \
  "generativearchitects/slay400:$SLAY400_VERSION" --version | grep -E ' (MaxHeapSize|ExitOnOutOfMemoryError) '
# endregion

# region: memory-more
docker run --rm --memory 512m -e SLAY400_GATEWAY_OPTS='-XX:MaxRAMPercentage=50 -XX:+PrintFlagsFinal' \
  "generativearchitects/slay400:$SLAY400_VERSION" --version | grep -E ' (MaxHeapSize|ExitOnOutOfMemoryError) '
# endregion

# region: java-opts
docker run --rm --memory 512m -e JAVA_OPTS=-XX:MaxRAMPercentage=50 -e SLAY400_GATEWAY_OPTS=-XX:+PrintFlagsFinal \
  "generativearchitects/slay400:$SLAY400_VERSION" --version | grep -E ' (MaxHeapSize|ExitOnOutOfMemoryError) '
# endregion

# region: java-opts-off
docker run --rm --memory 512m -e JAVA_OPTS=-XX:-ExitOnOutOfMemoryError -e SLAY400_GATEWAY_OPTS=-XX:+PrintFlagsFinal \
  "generativearchitects/slay400:$SLAY400_VERSION" --version | grep -E ' (MaxHeapSize|ExitOnOutOfMemoryError) '
# endregion
