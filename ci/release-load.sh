#!/usr/bin/env bash
# Takes over what ci/release-build.sh wrote, in the job that publishes (gateway kickoff 12): checks the SHA-256 of the
# archives, loads the image and checks that it is the one that was inspected and tested. Needs the containerd image store.
#
# Usage: ci/release-load.sh VERSION FOLDER
set -euo pipefail

VERSION=$1
FOLDER=$2
IMAGE=${IMAGE:-generativearchitects/slay400}
NAME=slay400-gateway-$VERSION

(cd "$FOLDER" && sha256sum -c "$NAME.tar.gz.sha256" "$NAME.zip.sha256")
docker load -i "$FOLDER/image.tar"
FOUND=$(docker image inspect --format '{{.Id}}' "$IMAGE:$VERSION")
if [ "$FOUND" != "$(cat "$FOLDER/image.id")" ]; then
  echo "FAILED: the loaded image is $FOUND, the checked one is $(cat "$FOLDER/image.id")" >&2
  exit 1
fi
echo "Loaded $IMAGE:$VERSION, $FOUND"
