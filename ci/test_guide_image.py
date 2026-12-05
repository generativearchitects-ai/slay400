#!/usr/bin/env python3
"""Tests of ci/guide_image.py: the form of the version on the page, and what its proof refuses."""
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import guide_image  # noqa: E402


class ExampleVersionTest(unittest.TestCase):

    def test_a_release_version_is_accepted(self):
        for version in ("0.1.0", "0.1.0-alpha.1", "12.3.4-rc.2"):
            self.assertEqual(guide_image.example_version(f"x\nexport SLAY400_VERSION={version}\n"), version)

    def test_anything_else_is_refused(self):
        for version in ("latest", "v0.1.0", "0.1", "0.1.0.1", "0.1.0-SNAPSHOT", "0.1.0+build", "", "$VERSION"):
            with self.assertRaises(ValueError, msg=version):
                guide_image.example_version(f"export SLAY400_VERSION={version}\n")

    def test_the_version_is_set_exactly_once(self):
        for steps in ("echo\n", "export SLAY400_VERSION=0.1.0\nexport SLAY400_VERSION=0.1.0\n"):
            with self.assertRaises(ValueError):
                guide_image.example_version(steps)

    def test_the_example_in_the_repository_passes(self):
        guide_image.example_version(guide_image.STEPS.read_text(encoding="utf-8"))


class ProofTest(unittest.TestCase):

    def test_the_built_image_and_nothing_else_passes(self):
        self.assertEqual(guide_image.problems("sha256:a", "sha256:a", "", "\n"), [])

    def test_another_image_a_pull_or_a_left_container_fails(self):
        self.assertEqual(len(guide_image.problems("sha256:a", "sha256:b", "", "")), 1)
        self.assertEqual(len(guide_image.problems("sha256:a", "sha256:a", "time image pull x", "")), 1)
        self.assertEqual(len(guide_image.problems("sha256:a", "sha256:a", "", "slay400\n")), 1)


if __name__ == "__main__":
    unittest.main()
