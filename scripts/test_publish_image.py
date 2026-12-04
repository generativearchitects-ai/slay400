#!/usr/bin/env python3
"""Tests of publish_image.py with a stand-in for the Docker command line and for what the registry answers: nothing is run,
logged in, pushed or read.
Needs Python 3 only; run with: python3 -m unittest discover -s scripts"""
import contextlib
import hashlib
import io
import json
import os
import unittest
from unittest import mock

import publish_image as pi

IMAGE = "generativearchitects/slay400"
# Invented values, only to see where they go.
CREDENTIALS = {"DOCKERHUB_USERNAME": "invented-user", "DOCKERHUB_TOKEN": "invented-token"}


def index(*platforms):
    """What a registry answers for an image of these platforms, each "os/architecture[/variant]"."""
    entries = []
    for number, platform in enumerate(platforms):
        parts = platform.split("/")
        entry = {"os": parts[0], "architecture": parts[1]}
        if len(parts) > 2:
            entry["variant"] = parts[2]
        entries.append({"digest": f"sha256:{number:064d}", "platform": entry})
    return json.dumps({"mediaType": "application/vnd.oci.image.index.v1+json", "manifests": entries}).encode()


def digest_of(raw):
    return "sha256:" + hashlib.sha256(raw).hexdigest()


GOOD = index("linux/amd64", "linux/arm64")


class Docker:
    """Records every call, the reads of the registry among them; fails the first call whose words start with `fail`.
    `holds` is what the registry answers for a reference, GOOD unless said otherwise (None: it cannot be asked)."""

    def __init__(self, *fail, holds=None):
        self.fail = list(fail)
        self.calls = []
        self.holds = holds or {}
        self.pauses = []

    def read(self, reference):
        self.calls.append((["read", reference], None))
        return self.holds.get(reference, GOOD)

    def __call__(self, args, stdin=None):
        self.calls.append((args, stdin))
        return 1 if self.fail and args[:len(self.fail)] == self.fail else 0

    def commands(self):
        return [" ".join(args) for args, _ in self.calls]


class PublishImageTest(unittest.TestCase):

    def run_main(self, version, docker, *extra, env=CREDENTIALS, digest=digest_of(GOOD)):
        out = io.StringIO()
        with mock.patch.dict(os.environ, env, clear=True), contextlib.redirect_stdout(out):
            code = pi.main(["--image", IMAGE, "--version", version, "--digest", digest, *extra], docker=docker,
                           read=docker.read, pause=docker.pauses.append)
        return code, out.getvalue()

    def test_a_version_without_a_prerelease_part_is_also_latest(self):
        docker = Docker()
        code, out = self.run_main("0.1.0", docker)
        self.assertEqual(0, code)
        self.assertEqual(["login --username invented-user --password-stdin", f"push {IMAGE}:0.1.0",
                          f"tag {IMAGE}:0.1.0 {IMAGE}:latest", f"push {IMAGE}:latest", f"read {IMAGE}:0.1.0",
                          f"read {IMAGE}:latest", "logout"], docker.commands())

    def test_a_prerelease_is_pushed_with_its_version_only(self):
        docker = Docker()
        code, out = self.run_main("0.1.0-alpha.1", docker)
        self.assertEqual(0, code)
        self.assertEqual(["login --username invented-user --password-stdin", f"push {IMAGE}:0.1.0-alpha.1",
                          f"read {IMAGE}:0.1.0-alpha.1", "logout"], docker.commands())
        self.assertNotIn("latest", out)

    def test_the_token_goes_to_standard_input_only(self):
        docker = Docker()
        _, out = self.run_main("0.1.0", docker)
        self.assertEqual("invented-token", docker.calls[0][1])
        self.assertFalse(any("invented-token" in command for command in docker.commands()))
        self.assertNotIn("invented-token", out)
        self.assertEqual([None] * 6, [stdin for _, stdin in docker.calls[1:]])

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

    # ---- the image read back after the push

    def assert_not_confirmed(self, code, out, docker):
        self.assertEqual(1, code)
        self.assertIn("::error::The image on Docker Hub is not confirmed", out)
        self.assertIn('see "Withdraw an image tag" in the README', out)
        self.assertIn("archives of v0.1.0 are attached", out)
        self.assertIn(f"pushed to Docker Hub: {IMAGE}:0.1.0, {IMAGE}:latest.", out)
        self.assertNotIn("OK:", out)
        self.assertEqual("logout", docker.commands()[-1])

    def test_a_push_of_one_platform_only_fails_and_says_what_is_there(self):
        one = index("linux/amd64")
        docker = Docker(holds={f"{IMAGE}:0.1.0": one, f"{IMAGE}:latest": one})
        code, out = self.run_main("0.1.0", docker, digest=digest_of(one))
        self.assert_not_confirmed(code, out, docker)
        self.assertIn(f"{IMAGE}:0.1.0 on Docker Hub is {digest_of(one)} with the platforms linux/amd64;", out)

    def test_another_digest_fails_though_the_platforms_are_right(self):
        other = GOOD + b" "
        docker = Docker(holds={f"{IMAGE}:0.1.0": other})
        code, out = self.run_main("0.1.0", docker)
        self.assert_not_confirmed(code, out, docker)
        self.assertIn(f"{IMAGE}:0.1.0 on Docker Hub is {digest_of(other)}", out)
        self.assertIn(f"expected {digest_of(GOOD)}", out)
        self.assertIn(f"Read back: {IMAGE}:latest", out)

    def test_latest_is_read_back_too(self):
        docker = Docker(holds={f"{IMAGE}:latest": index("linux/amd64")})
        code, out = self.run_main("0.1.0", docker)
        self.assert_not_confirmed(code, out, docker)
        self.assertIn(f"{IMAGE}:latest on Docker Hub is", out)

    def test_a_platform_more_less_other_or_twice_is_wrong(self):
        for platforms in (("linux/amd64", "linux/arm64", "unknown/unknown"), ("linux/amd64", "linux/amd64", "linux/arm64"),
                          ("linux/amd64", "linux/arm64/v7"), ("windows/amd64", "linux/arm64"), ()):
            with self.subTest(platforms=platforms):
                raw = index(*platforms)
                docker = Docker(holds={f"{IMAGE}:0.1.0": raw, f"{IMAGE}:latest": raw})
                code, out = self.run_main("0.1.0", docker, digest=digest_of(raw))
                self.assert_not_confirmed(code, out, docker)

    def test_the_variant_v8_of_arm64_is_arm64(self):
        raw = index("linux/arm64/v8", "linux/amd64")
        docker = Docker(holds={f"{IMAGE}:0.1.0-alpha.1": raw})
        self.assertEqual(0, self.run_main("0.1.0-alpha.1", docker, digest=digest_of(raw))[0])

    def test_what_is_not_an_index_is_not_the_image(self):
        for raw in (b'{"mediaType":"application/vnd.oci.image.manifest.v1+json","layers":[]}', b"not json", b"[]"):
            with self.subTest(raw=raw):
                docker = Docker(holds={f"{IMAGE}:0.1.0": raw, f"{IMAGE}:latest": raw})
                code, out = self.run_main("0.1.0", docker, digest=digest_of(raw))
                self.assert_not_confirmed(code, out, docker)
                self.assertIn("with no index of platforms", out)

    def test_a_tag_that_cannot_be_read_is_tried_again_and_then_fails(self):
        docker = Docker(holds={f"{IMAGE}:0.1.0": None})
        code, out = self.run_main("0.1.0", docker)
        self.assert_not_confirmed(code, out, docker)
        self.assertEqual(pi.ATTEMPTS, docker.commands().count(f"read {IMAGE}:0.1.0"))
        self.assertEqual([pi.PAUSE] * (pi.ATTEMPTS - 1), docker.pauses)
        self.assertIn("could not be read back", out)

    def test_a_tag_that_can_be_read_at_the_second_attempt_passes(self):
        answers = [None, GOOD]
        docker = Docker()
        docker.read = lambda reference: answers.pop(0)
        self.assertEqual(0, self.run_main("0.1.0-alpha.1", docker)[0])
        self.assertEqual([pi.PAUSE], docker.pauses)

    def test_without_a_digest_nothing_is_pushed(self):
        for digest in ("", "latest", "sha256:abc"):
            docker = Docker()
            code, out = self.run_main("0.1.0", docker, digest=digest)
            self.assertEqual(1, code)
            self.assertEqual([], docker.calls)
            self.assertIn("is not a sha256 digest", out)

    def test_show_only_reads_and_needs_no_credentials(self):
        docker = Docker()
        out = io.StringIO()
        with mock.patch.dict(os.environ, {}, clear=True), contextlib.redirect_stdout(out):
            code = pi.main(["--show", "base:tag"], docker=docker, read=docker.read)
        self.assertEqual(0, code)
        self.assertEqual(["read base:tag"], docker.commands())
        self.assertEqual(f"{digest_of(GOOD)} linux/amd64,linux/arm64\n", out.getvalue())
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(2, pi.main(["--show", "base:tag"], docker=docker, read=lambda reference: None))

    def test_a_dry_run_runs_nothing(self):
        docker = Docker()
        code, out = self.run_main("0.1.0", docker, "--dry-run", env={})
        self.assertEqual(0, code)
        self.assertEqual([], docker.calls)
        self.assertEqual(f"DRY RUN: would push {IMAGE}:0.1.0, then read it back\n"
                         f"DRY RUN: would push {IMAGE}:latest, then read it back\n", out)


if __name__ == "__main__":
    unittest.main()
