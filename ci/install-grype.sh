#!/usr/bin/env bash
# Installs Grype into a folder, from the release of the tool itself, checked against a checksum that is written here, not
# fetched next to the file (gateway kickoff 17, decision 177). Change the version and the checksum together, in a pull
# request that names the release notes read: https://github.com/anchore/grype/releases (licence Apache-2.0).
set -euo pipefail
dest="${1:?folder}"
version="0.124.0"
sha256="eac3d7bfde660dcf286c32da3e470e1dd957fe5fe31bf4b32967587b35fb28fe"   # grype_0.124.0_linux_amd64.tar.gz
mkdir -p "$dest"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
curl -fsSL -o "$tmp/grype.tar.gz" "https://github.com/anchore/grype/releases/download/v${version}/grype_${version}_linux_amd64.tar.gz"
echo "$sha256  $tmp/grype.tar.gz" | sha256sum -c -
tar -xzf "$tmp/grype.tar.gz" -C "$dest" grype
"$dest/grype" version | head -n 3
