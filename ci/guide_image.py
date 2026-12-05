#!/usr/bin/env python3
"""The image that the example of the guide "Run in a container" runs (gateway kickoff 14, decision 163): built from this
commit and tagged with the name and the example version that the page uses, so that "docker run" finds it on the machine.

Usage:
  guide_image.py version          prints the version the example sets; fails unless it has the form of a release version
  guide_image.py build STATE      builds the image under that name from gateway-server/target/dist and notes it in STATE
  guide_image.py verify STATE     after the examples: the name still means the image that was built, nothing was pulled,
                                  and no container of the example is left

It never pulls the image and never logs in; the build of the Dockerfile fetches its base image, pinned by digest.
"build" needs the distribution of "./mvnw -B package".
"""
import json
import re
import subprocess
import sys
import time
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(REPO / "scripts"))
from check_release_tag import TAG  # noqa: E402  the form of a release version, in one place

STEPS = REPO / "docs" / "examples" / "run-in-a-container" / "steps.sh"
IMAGE = "generativearchitects/slay400"
CONTAINERS = ("slay400", "slay400-file")
_SET = re.compile(r"^export SLAY400_VERSION=(.*)$", re.MULTILINE)


def example_version(steps: str) -> str:
    """The version the example sets, or ValueError: set exactly once, and a release version, never a snapshot."""
    found = _SET.findall(steps)
    if len(found) != 1:
        raise ValueError(f"the example must set SLAY400_VERSION exactly once, found {len(found)}")
    version = found[0].strip()
    if not TAG.fullmatch("v" + version) or "SNAPSHOT" in version.upper():
        raise ValueError(f"SLAY400_VERSION={version!r} has not the form of a release version (MAJOR.MINOR.PATCH, "
                         "optionally with a pre-release part such as -alpha.1, never a snapshot)")
    return version


def problems(built_id: str, id_now: str, pulls: str, containers: str) -> list[str]:
    """What shows that the examples did not run the image that was built, or left something behind."""
    found = []
    if id_now != built_id:
        found.append(f"the name now means {id_now}, not the image that was built, {built_id}")
    if pulls.strip():
        found.append("an image was pulled while the examples ran:\n" + pulls.strip())
    if containers.strip():
        found.append("containers of the example are left: " + " ".join(containers.split()))
    return found


def docker(*args: str) -> str:
    return subprocess.run(["docker", *args], check=True, capture_output=True, text=True).stdout


def image_id(name: str) -> str:
    return docker("image", "inspect", "-f", "{{.Id}}", name).strip()


def build(state: Path, version: str) -> None:
    name = f"{IMAGE}:{version}"
    revision = subprocess.run(["git", "-C", str(REPO), "rev-parse", "HEAD"], check=True, capture_output=True,
                              text=True).stdout.strip()
    subprocess.run(["docker", "build", "--build-arg", f"REVISION={revision}", "-t", name, str(REPO)], check=True)
    built = image_id(name)
    # Events are noted from the next second on: whatever the build itself fetched is before it.
    time.sleep(2)
    state.write_text(json.dumps({"name": name, "id": built, "since": int(time.time())}), encoding="utf-8")
    print(f"Built {name}: {built}")


def verify(state: Path) -> int:
    noted = json.loads(state.read_text(encoding="utf-8"))
    pulls = docker("events", "--since", str(noted["since"]), "--until", str(int(time.time()) + 1),
                   "--filter", "type=image", "--filter", "event=pull")
    filters = [argument for name in CONTAINERS for argument in ("--filter", f"name=^/{name}$")]
    containers = docker("ps", "-a", "--format", "{{.Names}}", *filters)
    found = problems(noted["id"], image_id(noted["name"]), pulls, containers)
    for problem in found:
        print("FAIL: " + problem)
    if not found:
        print(f"OK: {noted['name']} is still the image that was built, {noted['id']}; nothing was pulled; "
              "no container of the example is left")
    return 1 if found else 0


def main(argv: list[str]) -> int:
    try:
        version = example_version(STEPS.read_text(encoding="utf-8"))
    except ValueError as error:
        print(f"FAIL: {error}")
        return 1
    if argv == ["version"]:
        print(version)
        return 0
    if len(argv) == 2 and argv[0] == "build":
        build(Path(argv[1]), version)
        return 0
    if len(argv) == 2 and argv[0] == "verify":
        return verify(Path(argv[1]))
    print(__doc__)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
