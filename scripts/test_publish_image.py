#!/usr/bin/env python3
"""Tests of publish_image.py with a stand-in for the Docker command line: nothing is run, logged in or pushed.
Needs Python 3 only; run with: python3 -m unittest discover -s scripts"""
import contextlib
import io
import os
import unittest
from unittest import mock

import publish_image as pi

IMAGE = "generativearchitects/slay400"
# Invented values, only to see where they go.
CREDENTIALS = {"DOCKERHUB_USERNAME": "invented-user", "DOCKERHUB_TOKEN": "invented-token"}


class Docker:
    """Records every call; fails the first call whose words start with `fail`."""

    def __init__(self, *fail):
        self.fail = list(fail)
        self.calls = []

    def __call__(self, args, stdin=None):
        self.calls.append((args, stdin))
        return 1 if self.fail and args[:len(self.fail)] == self.fail else 0

    def commands(self):
        return [" ".join(args) for args, _ in self.calls]


class PublishImageTest(unittest.TestCase):

    def run_main(self, version, docker, *extra, env=CREDENTIALS):
        out = io.StringIO()
        with mock.patch.dict(os.environ, env, clear=True), contextlib.redirect_stdout(out):
            code = pi.main(["--image", IMAGE, "--version", version, *extra], docker=docker)
        return code, out.getvalue()

    def test_a_version_without_a_prerelease_part_is_also_latest(self):
        docker = Docker()
        code, out = self.run_main("0.1.0", docker)
        self.assertEqual(0, code)
        self.assertEqual(["login --username invented-user --password-stdin", f"push {IMAGE}:0.1.0",
                          f"tag {IMAGE}:0.1.0 {IMAGE}:latest", f"push {IMAGE}:latest", "logout"], docker.commands())

    def test_a_prerelease_is_pushed_with_its_version_only(self):
        docker = Docker()
        code, out = self.run_main("0.1.0-alpha.1", docker)
        self.assertEqual(0, code)
        self.assertEqual(["login --username invented-user --password-stdin", f"push {IMAGE}:0.1.0-alpha.1", "logout"],
                         docker.commands())
        self.assertNotIn("latest", out)

    def test_the_token_goes_to_standard_input_only(self):
        docker = Docker()
        _, out = self.run_main("0.1.0", docker)
        self.assertEqual("invented-token", docker.calls[0][1])
        self.assertFalse(any("invented-token" in command for command in docker.commands()))
        self.assertNotIn("invented-token", out)
        self.assertEqual([None] * 4, [stdin for _, stdin in docker.calls[1:]])

    def test_a_failed_login_pushes_nothing_and_says_so(self):
        docker = Docker("login")
        code, out = self.run_main("0.1.0", docker)
        self.assertEqual(1, code)
        self.assertEqual(1, len(docker.calls))
        self.assertIn("pushed to Docker Hub: no tag of the image.", out)
        self.assertIn(f"Not published, or not confirmed: {IMAGE}:0.1.0, {IMAGE}:latest.", out)
        self.assertIn("archives of v0.1.0 are attached", out)

    def test_a_failed_push_of_the_version_stops_before_latest(self):
        docker = Docker("push", f"{IMAGE}:0.1.0")
        code, out = self.run_main("0.1.0", docker)
        self.assertEqual(1, code)
        self.assertNotIn(f"push {IMAGE}:latest", docker.commands())
        self.assertEqual("logout", docker.commands()[-1])
        self.assertIn(f"The push of {IMAGE}:0.1.0 failed.", out)

    def test_a_failed_push_of_latest_says_that_the_version_is_published(self):
        docker = Docker("push", f"{IMAGE}:latest")
        code, out = self.run_main("0.1.0", docker)
        self.assertEqual(1, code)
        self.assertIn(f"pushed to Docker Hub: {IMAGE}:0.1.0.", out)
        self.assertIn(f"Not published, or not confirmed: {IMAGE}:latest.", out)
        self.assertEqual("logout", docker.commands()[-1])

    def test_a_failed_tag_is_a_failure(self):
        docker = Docker("tag")
        code, out = self.run_main("0.1.0", docker)
        self.assertEqual(1, code)
        self.assertIn(f"Tagging {IMAGE}:latest failed.", out)

    def test_without_the_credentials_docker_is_not_called(self):
        for env in ({}, {"DOCKERHUB_USERNAME": "invented-user"}, {"DOCKERHUB_TOKEN": "invented-token"}):
            docker = Docker()
            code, out = self.run_main("0.1.0", docker, env=env)
            self.assertEqual(1, code)
            self.assertEqual([], docker.calls)
            self.assertIn("is not set", out)

    def test_a_dry_run_runs_nothing(self):
        docker = Docker()
        code, out = self.run_main("0.1.0", docker, "--dry-run", env={})
        self.assertEqual(0, code)
        self.assertEqual([], docker.calls)
        self.assertEqual(f"DRY RUN: would push {IMAGE}:0.1.0\nDRY RUN: would push {IMAGE}:latest\n", out)


if __name__ == "__main__":
    unittest.main()
