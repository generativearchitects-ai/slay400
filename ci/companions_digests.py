#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Asks Docker Hub, read-only and without an account, for the digest of the index of every image of companions/compose.yaml
that is pinned by one, and says whether it is still the digest pinned there (gateway kickoff 18). It is a tool for the
person who updates the pins, not a step of the build: the build never asks a registry what a pin means.

Usage: companions_digests.py [--compose companions/compose.yaml]
Exit code 0: every pin is what the registry says for its tag. 1: one is not. 2: the registry could not be asked.
"""
import argparse
import hashlib
import json
import re
import sys
import urllib.error
import urllib.request
from pathlib import Path

IMAGE = re.compile(r"^\s*image:\s*(?P<name>[a-z0-9./_-]+):(?P<tag>[A-Za-z0-9._-]+)@sha256:(?P<digest>[0-9a-f]{64})\s*(?:#.*)?$")
ACCEPT = ", ".join([
    "application/vnd.oci.image.index.v1+json",
    "application/vnd.docker.distribution.manifest.list.v2+json",
    "application/vnd.oci.image.manifest.v1+json",
    "application/vnd.docker.distribution.manifest.v2+json",
])


def pins(text: str) -> list[tuple[str, str, str]]:
    """(name, tag, digest) of each image line that has a digest."""
    return [(m["name"], m["tag"], m["digest"]) for m in map(IMAGE.match, text.splitlines()) if m]


def repository(name: str) -> str:
    return name if "/" in name else f"library/{name}"


def registry_digest(name: str, tag: str) -> str:
    repo = repository(name)
    with urllib.request.urlopen(f"https://auth.docker.io/token?service=registry.docker.io&scope=repository:{repo}:pull", timeout=30) as r:
        token = json.load(r)["token"]
    request = urllib.request.Request(f"https://registry-1.docker.io/v2/{repo}/manifests/{tag}",
                                     headers={"Authorization": f"Bearer {token}", "Accept": ACCEPT})
    with urllib.request.urlopen(request, timeout=30) as r:
        return hashlib.sha256(r.read()).hexdigest()


def main(argv) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--compose", default=str(Path(__file__).resolve().parent.parent / "companions" / "compose.yaml"))
    args = parser.parse_args(argv)
    status = 0
    for name, tag, digest in pins(Path(args.compose).read_text(encoding="utf-8")):
        try:
            found = registry_digest(name, tag)
        except (urllib.error.URLError, OSError, KeyError, ValueError) as error:
            print(f"{name}:{tag}: the registry could not be asked ({error})")
            return 2
        same = found == digest
        print(f"{'ok      ' if same else 'DIFFERS '}{name}:{tag} pinned {digest[:12]}, registry {found[:12]}")
        if not same:
            status = 1
    return status


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
