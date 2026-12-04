#!/usr/bin/env bash
# Prepares the Docker of a GitHub-hosted Ubuntu runner for an image of two architectures with the Docker command line only
# (gateway kickoff 12): turns on the containerd image store, which can build, hold, run, save and push one image of
# several platforms, and with --emulate-arm64 installs QEMU from Ubuntu's archive, so that the steps of the Dockerfile and
# the gateway itself run for linux/arm64. It changes the machine it runs on: it is for a runner that is thrown away.
#
# Usage: ci/docker-multiarch.sh [--emulate-arm64]
set -euo pipefail

if [ "${CI:-}" != "true" ]; then
  echo "ci/docker-multiarch.sh: it reconfigures Docker and runs only in CI" >&2
  exit 1
fi

if [ "${1:-}" = "--emulate-arm64" ]; then
  sudo apt-get update -qq
  # Ubuntu 26.04: qemu-user holds the static emulators, qemu-user-binfmt registers them with the kernel.
  sudo apt-get install -y -qq --no-install-recommends qemu-user qemu-user-binfmt
  dpkg-query -W -f='${Package} ${Version}\n' qemu-user qemu-user-binfmt
  grep -H -E '^(enabled|flags)' /proc/sys/fs/binfmt_misc/qemu-aarch64
fi

CONFIG=/etc/docker/daemon.json
CURRENT='{}'
if sudo test -s "$CONFIG"; then CURRENT=$(sudo cat "$CONFIG"); fi
echo "$CURRENT" | jq '.features["containerd-snapshotter"] = true' | sudo tee "$CONFIG" >/dev/null
sudo systemctl restart docker
docker version --format 'Docker {{.Server.Version}}'
docker info --format '{{json .DriverStatus}}' | grep 'io.containerd.snapshotter' \
  || { echo "ci/docker-multiarch.sh: the containerd image store is not in use" >&2; exit 1; }
