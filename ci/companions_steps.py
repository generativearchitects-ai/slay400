#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Prints the commands of named regions of docs/examples/companions/commands.sh, so that the job `companions` runs the
commands of the guides and not a copy of them (gateway kickoff 18).

Usage: companions_steps.py REGION [REGION ...]     prints their lines, in the order asked, for a shell to run
       companions_steps.py --list                  prints the names of the regions
Exit code 2: a region does not exist.
"""
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(REPO / "scripts" / "docs"))
import _snippets  # noqa: E402

COMMANDS = REPO / "docs" / "examples" / "companions" / "commands.sh"


def regions() -> dict[str, list[str]]:
    return _snippets.regions_in(COMMANDS.read_text(encoding="utf-8"))


def main(argv) -> int:
    found = regions()
    if argv == ["--list"]:
        print("\n".join(found))
        return 0
    if not argv:
        print(__doc__, file=sys.stderr)
        return 2
    missing = [name for name in argv if name not in found]
    if missing:
        print("companions_steps.py: no region " + ", ".join(missing), file=sys.stderr)
        return 2
    for name in argv:
        print("\n".join(found[name]))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
