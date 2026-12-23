#!/usr/bin/env bash
# Everything a release does before it publishes anything (gateway kickoff 12, decision 155), in one place so that the
# release workflow and the dry run of the build workflow run the same: sets the version in this checkout (nothing is
# committed), builds with the tests, names and checks the archives, builds the image for linux/amd64 and linux/arm64 and
# checks it. It logs in to nothing, uploads nothing and pushes nothing. Needs ci/docker-multiarch.sh --emulate-arm64 first.
#
# Usage: ci/release-build.sh VERSION OUTPUT_FOLDER
# OUTPUT_FOLDER receives the two archives, their .sha256 files, the image as image.tar and its ID as image.id.
# IMAGE is the repository of the image (default generativearchitects/slay400).
set -euo pipefail

VERSION=$1
mkdir -p "$2"
OUT=$(cd "$2" && pwd)
IMAGE=${IMAGE:-generativearchitects/slay400}
REVISION=$(git rev-parse HEAD)
NAME=slay400-gateway-$VERSION
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

fail() {
  echo "FAILED: $*" >&2
  exit 1
}

echo "== The version, $VERSION, in this checkout only"
./mvnw -B versions:set -DnewVersion="$VERSION" -DprocessAllModules=true -DgenerateBackupPoms=false -DupdateBuildOutputTimestamp=false

echo "== Build and test"
# The commit goes into the manifest of the jar, for rpgapi_build_info, as it goes into the label of the image below.
./mvnw -B clean verify -Dslay400.revision="$REVISION"

echo "== The archives"
for ext in tar.gz zip; do
  [ -f "gateway-server/target/$NAME.$ext" ] || fail "the build did not write gateway-server/target/$NAME.$ext"
  cp "gateway-server/target/$NAME.$ext" "$OUT/"
  (cd "$OUT" && sha256sum "$NAME.$ext" > "$NAME.$ext.sha256")
done
(cd "$OUT" && sha256sum -c "$NAME.tar.gz.sha256" "$NAME.zip.sha256")
ci/no-jt400.sh gateway-server/target/dist "$OUT/$NAME.tar.gz" "$OUT/$NAME.zip"

for ext in tar.gz zip; do
  mkdir "$WORK/$ext"
  case $ext in
    tar.gz) tar -xzf "$OUT/$NAME.$ext" -C "$WORK/$ext" ;;
    zip) unzip -q "$OUT/$NAME.$ext" -d "$WORK/$ext" ;;
  esac
  [ "$(ls -A "$WORK/$ext")" = "$NAME" ] || fail "the top folder of the $ext is not $NAME"
  [ "$(cat "$WORK/$ext/$NAME/VERSION")" = "$VERSION" ] || fail "the VERSION file of the $ext does not say $VERSION"
  PRINTED=$("$WORK/$ext/$NAME/bin/slay400-gateway" --version)
  echo "$NAME.$ext: slay400-gateway --version prints: $PRINTED"
  [ "$PRINTED" = "slay400-gateway $VERSION" ] || fail "--version of the $ext prints '$PRINTED'"
done

echo "== install.sh finds the archive under the names it asks for"
mkdir -p "$WORK/releases/download/v$VERSION"
cp "$OUT/$NAME".* "$WORK/releases/download/v$VERSION/"
SLAY400_GATEWAY_RELEASES_URL="file://$WORK/releases" sh install.sh "$VERSION" "$WORK/installed"
[ "$("$WORK/installed/bin/slay400-gateway" --version)" = "slay400-gateway $VERSION" ] || fail "the installed gateway has another version"

echo "== The image, for linux/amd64 and linux/arm64"
# Without provenance attestations: the image is the two platforms and nothing else.
docker build --platform linux/amd64,linux/arm64 --provenance=false \
  --build-arg VERSION="$VERSION" --build-arg REVISION="$REVISION" -t "$IMAGE:$VERSION" .
ci/inspect-image.sh "$IMAGE:$VERSION" "$VERSION" "$REVISION"
ci/no-jt400.sh gateway-server/target/dist --image "$IMAGE:$VERSION"
IMAGE="$IMAGE:$VERSION" ci/container-test.sh

echo "== The image, saved for the job that publishes it"
docker save "$IMAGE:$VERSION" -o "$OUT/image.tar"
docker image inspect --format '{{.Id}}' "$IMAGE:$VERSION" > "$OUT/image.id"
# The publishing job expects the registry to report image.id for the tags it pushes. That holds only if the ID is the
# digest of the image's index, the document that a push of both platforms sends.
python3 -I - "$OUT/image.tar" "$(cat "$OUT/image.id")" <<'PYTHON' || fail "image.id is not the digest of the image's index"
import hashlib, json, sys, tarfile
image_id = sys.argv[2]
with tarfile.open(sys.argv[1]) as archive:
    def read(name):
        return archive.extractfile(name).read()
    top = json.loads(read("index.json"))["manifests"]
    held = ", ".join(f'{d["digest"]} ({d["mediaType"]})' for d in top)
    print(f"image.id {image_id}; the saved image holds {held}")
    if [d["digest"] for d in top] != [image_id]:
        sys.exit(1)
    raw = read("blobs/" + image_id.replace(":", "/"))
    platforms = sorted(f'{d["platform"]["os"]}/{d["platform"]["architecture"]}' for d in json.loads(raw)["manifests"])
    if "sha256:" + hashlib.sha256(raw).hexdigest() != image_id or platforms != ["linux/amd64", "linux/arm64"]:
        sys.exit(1)
    print("image.id is the SHA-256 of the index of " + " and ".join(platforms))
PYTHON

echo "== What a release of $VERSION publishes"
(cd "$OUT" && ls -l)
cat "$OUT/$NAME".*.sha256
echo "image $IMAGE:$VERSION, $(cat "$OUT/image.id")"
