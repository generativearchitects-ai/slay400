#!/usr/bin/env python3
"""Pushes the container image of a release to Docker Hub with the Docker command line (gateway kickoff 12, Part B,
decision 159): the tag of the version always, "latest" only for a version without a pre-release part. The image
<repository>:<version> must be in the local Docker already, built and checked; this script builds nothing.

Usage: publish_image.py [--dry-run] --image REPOSITORY --version VERSION

Needs DOCKERHUB_USERNAME and DOCKERHUB_TOKEN in the environment. The token goes to "docker login" on standard input,
never on a command line, and is never printed; "docker logout" follows in every case. --dry-run only says which tags
would be pushed: it reads neither variable and runs nothing.

It runs after the archives are attached to the GitHub Release, so when it fails it says what is published and what is not.
Exit code 0: every tag pushed; 1: a failure, printed on standard output.
"""
import argparse
import os
import subprocess
import sys


def tags_for(version: str) -> list[str]:
    """The tags of a release: a version with a pre-release part never moves "latest"."""
    return [version] if "-" in version else [version, "latest"]


def run_docker(args: list[str], stdin: str | None = None) -> int:
    sys.stdout.flush()
    return subprocess.run(["docker", *args], input=stdin, text=True).returncode


def state(image: str, version: str, pushed: list[str], missing: list[str]) -> str:
    """What is published and what is not, after a failure."""
    done = ", ".join(f"{image}:{tag}" for tag in pushed) or "no tag of the image"
    open_ = ", ".join(f"{image}:{tag}" for tag in missing)
    return (f"Published: the archives of v{version} are attached to its GitHub Release; pushed to Docker Hub: {done}.\n"
            f"Not published, or not confirmed: {open_}.\n"
            "To finish, use \"Re-run failed jobs\" on this run (see \"Release\" in the README).")


def publish(image: str, version: str, username: str, token: str, docker=run_docker) -> int:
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
    finally:
        docker(["logout"])
    print("OK: pushed " + ", ".join(f"{image}:{tag}" for tag in pushed))
    return 0


def main(argv, docker=run_docker):
    parser = argparse.ArgumentParser(description="Pushes the container image of a release to Docker Hub.")
    parser.add_argument("--image", required=True, help="the repository, without a tag")
    parser.add_argument("--version", required=True)
    parser.add_argument("--dry-run", action="store_true", help="say what would be pushed, and do nothing")
    args = parser.parse_args(argv)
    if args.dry_run:
        for tag in tags_for(args.version):
            print(f"DRY RUN: would push {args.image}:{tag}")
        return 0
    username, token = os.environ.get("DOCKERHUB_USERNAME"), os.environ.get("DOCKERHUB_TOKEN")
    if not username or not token:
        print("::error::DOCKERHUB_USERNAME or DOCKERHUB_TOKEN is not set. The image is not published.")
        print(state(args.image, args.version, [], tags_for(args.version)))
        return 1
    return publish(args.image, args.version, username, token, docker)


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
