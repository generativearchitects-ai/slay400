#!/usr/bin/env bash
# Inspects the image of a release for both architectures (gateway kickoff 12): the image is one of exactly linux/amd64 and
# linux/arm64; for each, the labels, the user, the version the gateway prints, the files of the distribution and nothing
# else under /opt/slay400, no configuration, bundle or secret, and no JTOpen (decision 143). Needs the containerd image
# store, the distribution in gateway-server/target/dist, and emulation for the architecture that is not the machine's.
#
# Usage: ci/inspect-image.sh IMAGE VERSION REVISION
set -euo pipefail

IMAGE=$1
VERSION=$2
REVISION=$3
DIST=gateway-server/target/dist
WORK=$(mktemp -d)
CONTAINER=""

cleanup() {
  [ -z "$CONTAINER" ] || docker rm -f "$CONTAINER" >/dev/null 2>&1 || true
  chmod -R u+rwX "$WORK" 2>/dev/null || true
  rm -rf "$WORK"
}
trap cleanup EXIT

fail() {
  echo "FAILED: $*" >&2
  exit 1
}

echo "== The platforms of $IMAGE"
docker save "$IMAGE" -o "$WORK/image.tar"
mkdir "$WORK/oci"
tar -xf "$WORK/image.tar" -C "$WORK/oci"
python3 -I - "$WORK/oci" <<'PYTHON' || fail "the image is not one of exactly linux/amd64 and linux/arm64"
import json, pathlib, sys
root = pathlib.Path(sys.argv[1])

def blob(descriptor):
    algorithm, value = descriptor["digest"].split(":")
    return root / "blobs" / algorithm / value

def platforms(index):
    for descriptor in index["manifests"]:
        if "index" in descriptor["mediaType"] or "manifest.list" in descriptor["mediaType"]:
            yield from platforms(json.loads(blob(descriptor).read_text()))
        else:
            manifest = json.loads(blob(descriptor).read_text())
            config = json.loads(blob(manifest["config"]).read_text())
            # Every layer of every platform is in the saved image, so that the search for JTOpen sees them all.
            missing = [layer["digest"] for layer in manifest["layers"] if not blob(layer).is_file()]
            if missing:
                sys.exit(f"layers missing from the saved image: {missing}")
            yield f'{config["os"]}/{config["architecture"]}', descriptor["digest"], len(manifest["layers"])

found = list(platforms(json.loads((root / "index.json").read_text())))
for platform, digest, layers in found:
    print(f"{platform}: manifest {digest}, {layers} layers")
sys.exit(0 if sorted(p for p, _, _ in found) == ["linux/amd64", "linux/arm64"] else 1)
PYTHON

for PLATFORM in linux/amd64 linux/arm64; do
  echo "== $PLATFORM"
  case $PLATFORM in
    linux/amd64) MACHINE=x86_64 ;;
    linux/arm64) MACHINE=aarch64 ;;
  esac
  FOUND=$(docker run --rm --platform "$PLATFORM" --read-only --entrypoint uname "$IMAGE" -m)
  [ "$FOUND" = "$MACHINE" ] || fail "$PLATFORM runs as $FOUND"

  CONTAINER=$(docker create --platform "$PLATFORM" "$IMAGE")
  docker inspect --format '{{json .Config}}' "$CONTAINER" > "$WORK/config.json"
  python3 -I - "$WORK/config.json" "$VERSION" "$REVISION" <<'PYTHON' || fail "$PLATFORM: labels, user or environment"
import json, re, sys
config = json.load(open(sys.argv[1], encoding="utf-8"))
version, revision = sys.argv[2], sys.argv[3]
labels = config["Labels"]
expected = {
    "org.opencontainers.image.version": version,
    "org.opencontainers.image.revision": revision,
    "org.opencontainers.image.source": "https://github.com/generativearchitects-ai/slay400",
    "org.opencontainers.image.licenses": "BUSL-1.1",
}
wrong = [f"label {key} is {labels.get(key)!r}, not {value!r}" for key, value in expected.items() if labels.get(key) != value]
if config["User"] != "10001:10001":
    wrong.append(f"the user is {config['User']!r}")
names = [entry.split("=", 1)[0] for entry in config["Env"]]
wrong += [f"the environment has {n}" for n in names if re.search("TOKEN|PASSWORD|PASSPHRASE|SECRET|CREDENTIAL|KEY", n, re.I)]
for key in sorted(k for k in labels if k.startswith("org.opencontainers.image.")):
    print(f"  {key}={labels[key]}")
print(f"  user {config['User']}; environment: {', '.join(names)}")
print("\n".join(wrong))
sys.exit(1 if wrong else 0)
PYTHON

  ROOT="$WORK/root-$MACHINE"
  mkdir "$ROOT"
  docker export "$CONTAINER" | tar -x -C "$ROOT" --exclude='dev/*'
  docker rm "$CONTAINER" >/dev/null
  CONTAINER=""
  # The places of the operator are empty: no configuration, no bundle, no library, no secret.
  for folder in etc/slay400 var/lib/slay400/bundles opt/slay400/ext; do
    [ -d "$ROOT/$folder" ] || fail "$PLATFORM: no folder /$folder"
    [ -z "$(ls -A "$ROOT/$folder")" ] || fail "$PLATFORM: /$folder is not empty: $(ls -A "$ROOT/$folder")"
  done
  STRAY=$(find "$ROOT" -type f \( -name 'gateway.yaml' -o -name '*.rpgapi' \))
  [ -z "$STRAY" ] || fail "$PLATFORM: a configuration or a bundle in the image: $STRAY"
  # /opt/slay400 is the distribution, file for file, and the empty folder for the operator's libraries.
  rmdir "$ROOT/opt/slay400/ext"
  diff -r "$DIST" "$ROOT/opt/slay400" || fail "$PLATFORM: /opt/slay400 is not the distribution"
  ci/no-jt400.sh "$ROOT"
  chmod -R u+rwX "$ROOT"
  rm -rf "$ROOT"

  PRINTED=$(docker run --rm --platform "$PLATFORM" --read-only --tmpfs /tmp:rw,size=16m "$IMAGE" --version)
  echo "  --version: $PRINTED"
  [ "$PRINTED" = "slay400-gateway $VERSION" ] || fail "$PLATFORM: --version prints '$PRINTED'"
done
echo "The image $IMAGE passed the inspection of both platforms"
