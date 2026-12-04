#!/usr/bin/env python3
"""Pushes the container image of a release to Docker Hub with the Docker command line (gateway kickoff 12, Part B,
decision 159): the tag of the version always, "latest" only for a version without a pre-release part. The image
<repository>:<version> must be in the local Docker already, built and checked; this script builds nothing.

After the last push, and before "docker logout", it asks the registry what it holds for every tag pushed and fails unless
the digest of the tag is DIGEST, the ID of the image that was checked (the digest of its index, image.id of
ci/release-build.sh), and the index lists exactly linux/amd64 and linux/arm64. The digest is the SHA-256 of the bytes the
registry answers, "docker buildx imagetools inspect --raw". Nothing can be taken back: a failure says what is on Docker
Hub and points to the README.

Usage: publish_image.py --image REPOSITORY --version VERSION --digest DIGEST
       publish_image.py --dry-run --image REPOSITORY --version VERSION
       publish_image.py --show REFERENCE     (only reads: the digest and the platforms the registry holds)

Needs DOCKERHUB_USERNAME and DOCKERHUB_TOKEN in the environment. The token goes to "docker login" on standard input,
never on a command line, and is never printed; "docker logout" follows in every case. --dry-run only says which tags
would be pushed: it reads neither variable and runs nothing. --show reads neither variable and logs in to nothing.

It runs after the archives are attached to the GitHub Release, so when it fails it says what is published and what is not.
Exit code 0: every tag pushed and read back as it should be; 1: a failure, printed on standard output; with --show,
2: the registry could not be asked.
"""
import argparse
import hashlib
import json
import os
import re
import subprocess
import sys
import time

PLATFORMS = ["linux/amd64", "linux/arm64"]
DIGEST = re.compile(r"sha256:[0-9a-f]{64}")
ATTEMPTS = 3
PAUSE = 10  # seconds between two attempts to read a tag


def tags_for(version: str) -> list[str]:
    """The tags of a release: a version with a pre-release part never moves "latest"."""
    return [version] if "-" in version else [version, "latest"]


def run_docker(args: list[str], stdin: str | None = None) -> int:
    sys.stdout.flush()
    return subprocess.run(["docker", *args], input=stdin, text=True).returncode


def read_registry(reference: str) -> bytes | None:
    """The bytes the registry holds for reference, as it answers them; None if it could not be asked."""
    sys.stdout.flush()
    result = subprocess.run(["docker", "buildx", "imagetools", "inspect", "--raw", reference], capture_output=True)
    if result.returncode != 0:
        print(result.stderr.decode("utf-8", "replace").strip())
        return None
    return result.stdout


def describe(raw: bytes) -> tuple[str, list[str] | None]:
    """(digest, platforms) of what a registry answered: the platforms of an index, sorted, one per entry (an arm64
    variant other than v8 is named); None if the answer is not an index."""
    digest = "sha256:" + hashlib.sha256(raw).hexdigest()
    try:
        platforms = []
        for entry in json.loads(raw)["manifests"]:
            platform = entry.get("platform") or {}
            name = f"{platform.get('os', '?')}/{platform.get('architecture', '?')}"
            variant = platform.get("variant")
            if variant and not (name == "linux/arm64" and variant == "v8"):
                name += "/" + variant
            platforms.append(name)
    except (ValueError, KeyError, TypeError, AttributeError):
        return digest, None
    return digest, sorted(platforms)


def read_back(image: str, tags: list[str], digest: str, read, pause) -> list[str]:
    """What is wrong with the tags on the registry, one line for each wrong tag; nothing if every tag is the image."""
    wrong = []
    for tag in tags:
        reference = f"{image}:{tag}"
        for attempt in range(ATTEMPTS):
            if attempt:
                pause(PAUSE)
            raw = read(reference)
            if raw is not None:
                break
        if raw is None:
            wrong.append(f"{reference} was pushed but could not be read back: what it holds is not known.")
            continue
        found, platforms = describe(raw)
        holds = "no index of platforms" if platforms is None else "the platforms " + (", ".join(platforms) or "(none)")
        if found != digest or platforms != PLATFORMS:
            wrong.append(f"{reference} on Docker Hub is {found} with {holds}; expected {digest} with the platforms "
                         + ", ".join(PLATFORMS) + ".")
        else:
            print(f"Read back: {reference} is {found} with {holds}")
    return wrong


def state(image: str, version: str, pushed: list[str], missing: list[str]) -> str:
    """What is published and what is not, after a failure."""
    done = ", ".join(f"{image}:{tag}" for tag in pushed) or "no tag of the image"
    open_ = ", ".join(f"{image}:{tag}" for tag in missing)
    return (f"Published: the archives of v{version} are attached to its GitHub Release; pushed to Docker Hub: {done}.\n"
            f"Not published, or not confirmed: {open_}.\n"
            "To finish, use \"Re-run failed jobs\" on this run (see \"Release\" in the README).")


def publish(image: str, version: str, digest: str, username: str, token: str, docker=run_docker, read=read_registry,
            pause=time.sleep) -> int:
    tags = tags_for(version)
    pushed: list[str] = []

    def failed(what: str) -> int:
        print(f"::error::{what} The image is not completely published.")
        print(state(image, version, pushed, [tag for tag in tags if tag not in pushed]))
        return 1

    if docker(["login", "--username", username, "--password-stdin"], token) != 0:
        return failed("The login to Docker Hub failed.")
    try:
        for tag in tags:
            if tag != version and docker(["tag", f"{image}:{version}", f"{image}:{tag}"]) != 0:
                return failed(f"Tagging {image}:{tag} failed.")
            if docker(["push", f"{image}:{tag}"]) != 0:
                return failed(f"The push of {image}:{tag} failed.")
            pushed.append(tag)
        on_hub = ", ".join(f"{image}:{tag}" for tag in pushed)
        wrong = read_back(image, pushed, digest, read, pause)
        if wrong:
            print("::error::The image on Docker Hub is not confirmed to be the one that was checked.")
            print("\n".join(wrong))
            print(f"Published: the archives of v{version} are attached to its GitHub Release; pushed to Docker Hub: {on_hub}.\n"
                  "This job cannot take them back: see \"Withdraw an image tag\" in the README.")
            return 1
    finally:
        docker(["logout"])
    print("OK: pushed and read back " + on_hub)
    return 0


def main(argv, docker=run_docker, read=read_registry, pause=time.sleep):
    parser = argparse.ArgumentParser(description="Pushes the container image of a release to Docker Hub.")
    parser.add_argument("--image", help="the repository, without a tag")
    parser.add_argument("--version")
    parser.add_argument("--digest", help="the ID of the checked image, which every pushed tag must have on the registry")
    parser.add_argument("--dry-run", action="store_true", help="say what would be pushed, and do nothing")
    parser.add_argument("--show", metavar="REFERENCE", help="only read: print the digest and platforms the registry holds")
    args = parser.parse_args(argv)
    if args.show:
        raw = read(args.show)
        if raw is None:
            print(f"UNREADABLE: {args.show} could not be read from the registry")
            return 2
        digest, platforms = describe(raw)
        print(f"{digest} {','.join(platforms) if platforms is not None else '-'}")
        return 0
    if not args.image or not args.version:
        parser.error("--image and --version are required")
    if args.dry_run:
        for tag in tags_for(args.version):
            print(f"DRY RUN: would push {args.image}:{tag}, then read it back")
        return 0
    if not args.digest or not DIGEST.fullmatch(args.digest):
        print(f"::error::--digest is not a sha256 digest: {args.digest!r}. The image is not published.")
        print(state(args.image, args.version, [], tags_for(args.version)))
        return 1
    username, token = os.environ.get("DOCKERHUB_USERNAME"), os.environ.get("DOCKERHUB_TOKEN")
    if not username or not token:
        print("::error::DOCKERHUB_USERNAME or DOCKERHUB_TOKEN is not set. The image is not published.")
        print(state(args.image, args.version, [], tags_for(args.version)))
        return 1
    return publish(args.image, args.version, args.digest, username, token, docker, read, pause)


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
