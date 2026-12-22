#!/usr/bin/env bash
# The check of a pull request (gateway kickoff 17, rule 4): build the distribution and the image of HEAD and of the base commit,
# scan both, and fail on a high or critical finding with a fix that the base does not have. Nothing is pushed or logged in to.
#
#   ci/pr-vulnerabilities.sh <base-commit> <work-dir>
set -euo pipefail
base="${1:?base commit}"
work="${2:?work dir}"
root="$(git rev-parse --show-toplevel)"
mkdir -p "$work"

scan() { # <name> <source-dir>
  local name="$1" src="$2" out="$work/$1"
  mkdir -p "$out"
  (cd "$src" && ./mvnw -B -q package -DskipTests)
  (cd "$src/gateway-server/target" && grype dir:dist -o json -q > "$out/dist.json")
  (cd "$src" && docker build -q --build-arg REVISION="$(git rev-parse HEAD)" -t "vuln-$name" . > /dev/null)
  # The image from the local daemon holds the host's platform; the weekly run scans both platforms of what is released.
  grype "docker:vuln-$name" -o json -q > "$out/image.json"
}

git worktree add --detach "$work/base-src" "$base" > /dev/null
scan head "$root"
scan base "$work/base-src"
git worktree remove --force "$work/base-src"

python3 "$root/ci/vuln_scan.py" compare --exceptions "$root/.github/vulnerability-exceptions.json" --base "$work/base" --head "$work/head"
