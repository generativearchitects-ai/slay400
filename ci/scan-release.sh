#!/usr/bin/env bash
# Scans one published release of the gateway (gateway kickoff 17, decision 177): the archives from the GitHub Release and both
# platforms of the image from Docker Hub, as published. Nothing is built here, nothing is logged in to, no secret is read.
#
#   ci/scan-release.sh <version> <output-dir>
#
# Needs: grype on the PATH (see ci/install-grype.sh), gh with a token that can read this repository's releases (GH_TOKEN, the
# token of the run), curl and python3. Writes into <output-dir>:
#   meta.json            the tool, the database, the digests, the checksums, what could not be scanned and why
#   archive-tar.json, archive-zip.json, sbom.json      Grype results for the distribution
#   image-<arch>.json    Grype results for each platform of the image, pulled by digest
#   base-<arch>.json     the same for the newest image of the base line, to tell which base findings a newer digest fixes
set -euo pipefail

version="${1:?version}"
out="${2:?output directory}"
repo="${GITHUB_REPOSITORY:-generativearchitects-ai/slay400}"
image="generativearchitects/slay400"
# The base line of the Dockerfile without its pinned digest. Its current digest is what "a newer digest of the same base image"
# means here (kickoff 17, difference 2). Keep it equal to the FROM line of the Dockerfile; ci/test_vuln_scan.py checks that.
base_line="eclipse-temurin:21-jre-noble"

mkdir -p "$out"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
export GRYPE_CHECK_FOR_APP_UPDATE=false

notes="$out/notes.txt"
: > "$notes"
note() { echo "$1" >> "$notes"; echo "::notice::$version: $1"; }

# --- the archives -------------------------------------------------------------------------------------------------------------
fetched=0
mkdir -p "$work/dl"
if gh release download "v$version" --repo "$repo" --dir "$work/dl" \
    --pattern "slay400-gateway-$version.tar.gz" --pattern "slay400-gateway-$version.tar.gz.sha256" \
    --pattern "slay400-gateway-$version.zip" --pattern "slay400-gateway-$version.zip.sha256"; then
  if (cd "$work/dl" && sha256sum -c ./*.sha256 > "$work/sha.txt" 2>&1); then
    fetched=1
  else
    note "archives not scanned: the checksum of an archive does not match its .sha256 ($(tr '\n' ' ' < "$work/sha.txt"))"
  fi
else
  note "archives not scanned: they could not be downloaded from the GitHub Release"
fi
if [ "$fetched" = 1 ]; then
  # Untrusted files: each in its own empty folder.
  mkdir -p "$work/tar" "$work/zip"
  tar -xzf "$work/dl/slay400-gateway-$version.tar.gz" -C "$work/tar"
  python3 -I -c 'import sys,zipfile; zipfile.ZipFile(sys.argv[1]).extractall(sys.argv[2])' "$work/dl/slay400-gateway-$version.zip" "$work/zip"
  (cd "$work" && grype dir:tar -o json -q) > "$out/archive-tar.json"
  (cd "$work" && grype dir:zip -o json -q) > "$out/archive-zip.json"
  # The SBOM of the distribution too, in case it names what the files do not show.
  bom="$(cd "$work" && find tar -name bom.json -print -quit)"
  if [ -n "$bom" ]; then (cd "$work" && grype "sbom:$bom" -o json -q) > "$out/sbom.json"; fi
  cp "$work"/dl/*.sha256 "$out/"
fi

# --- the image ----------------------------------------------------------------------------------------------------------------
# An anonymous pull token is not a login: it is what Docker Hub hands to any client that reads a public repository.
token() { curl -fsS "https://auth.docker.io/token?service=registry.docker.io&scope=repository:$1:pull" | python3 -I -c 'import sys,json; print(json.load(sys.stdin)["token"])'; }
manifest() { # repository reference -> file, prints the digest of what was served
  local file="$3"
  curl -fsS -D "$work/h.txt" -o "$file" -H "Authorization: Bearer $(token "$1")" \
    -H 'Accept: application/vnd.oci.image.index.v1+json, application/vnd.docker.distribution.manifest.list.v2+json' \
    "https://registry-1.docker.io/v2/$1/manifests/$2"
  grep -i '^docker-content-digest:' "$work/h.txt" | tr -d '\r' | awk '{print $2}'
}
index_digest=""
if index_digest="$(manifest "$image" "$version" "$work/index.json" 2>"$work/err.txt")"; then
  platforms="$(python3 -I - "$work/index.json" <<'PY'
import json, sys
for m in json.load(open(sys.argv[1]))["manifests"]:
    p = m.get("platform", {})
    if p.get("os") == "linux" and p.get("architecture") in ("amd64", "arm64"):
        print(p["architecture"], m["digest"])
PY
)"
  for arch in amd64 arm64; do
    digest="$(awk -v a="$arch" '$1==a {print $2}' <<< "$platforms")"
    if [ -z "$digest" ]; then note "image $arch not scanned: the index of the tag has no linux/$arch"; continue; fi
    if ! grype "registry:$image@$digest" --platform "linux/$arch" -o json -q > "$out/image-$arch.json" 2> "$work/grype-err.txt"; then
      rm -f "$out/image-$arch.json"
      note "image $arch not scanned: the pull or the scan failed ($(tail -n 1 "$work/grype-err.txt" | cut -c1-200))"
    fi
  done
  echo "$platforms" > "$out/platforms.txt"
else
  note "image not scanned: the tag could not be read from Docker Hub ($(tr '\n' ' ' < "$work/err.txt" | cut -c1-200))"
  index_digest=""
fi

# --- the newest image of the base line ------------------------------------------------------------------------------------------
base_digest=""
if [ -f "$out/image-amd64.json" ] || [ -f "$out/image-arm64.json" ]; then
  if base_digest="$(manifest "library/${base_line%%:*}" "${base_line#*:}" "$work/base-index.json" 2>/dev/null)"; then
    for arch in amd64 arm64; do
      [ -f "$out/image-$arch.json" ] || continue
      grype "registry:${base_line%%:*}@$base_digest" --platform "linux/$arch" -o json -q > "$out/base-$arch.json" \
        || { rm -f "$out/base-$arch.json"; note "base $arch not compared: the newest base image could not be scanned"; }
    done
  else
    base_digest=""
    note "base image not compared: the newest digest of $base_line could not be read"
  fi
fi

# --- what was used ------------------------------------------------------------------------------------------------------------
grype db status -o json > "$work/db.json" 2>/dev/null || echo '{}' > "$work/db.json"
python3 -I - "$out" "$version" "$index_digest" "$base_digest" "$base_line" "$work/db.json" <<'PY'
import json, sys, os, subprocess
out, version, index_digest, base_digest, base_line, dbfile = sys.argv[1:7]
platforms = {}
p = os.path.join(out, "platforms.txt")
if os.path.exists(p):
    for line in open(p).read().split("\n"):
        if line.strip():
            arch, digest = line.split()
            platforms[arch] = digest
    os.remove(p)
db = json.load(open(dbfile))
meta = {
    "version": version,
    "tool": "grype",
    "toolVersion": subprocess.run(["grype", "version", "-o", "json"], capture_output=True, text=True).stdout,
    "database": db.get("built") or db.get("status", {}).get("built"),
    "databaseFrom": db.get("from") or db.get("status", {}).get("from"),
    "indexDigest": index_digest or None,
    "platformDigests": platforms,
    "baseLine": base_line,
    "newestBaseDigest": base_digest or None,
    "notes": [l for l in open(os.path.join(out, "notes.txt")).read().split("\n") if l],
}
try:
    meta["toolVersion"] = json.loads(meta["toolVersion"]).get("version")
except Exception:
    pass
json.dump(meta, open(os.path.join(out, "meta.json"), "w"), indent=2)
PY
rm -f "$notes"
echo "scanned $version into $out"
