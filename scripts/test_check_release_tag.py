#!/usr/bin/env python3
# Apache License 2.0, see scripts/docs/LICENSE. Adapted from scripts/test_check_release_tag.py of slay400-core at 8ae4a29 (decision 151); changed: the modules of the gateway, no pcml-bom; Docker Hub in place of Maven Central.
"""Tests of check_release_tag.py, on a small real git repository made for each test, and on this repository.
Needs Python 3 and git on PATH; run with: python3 -m unittest discover -s scripts"""
import contextlib
import io
import subprocess
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import check_release_tag as checker

REPO = Path(__file__).resolve().parent.parent
POM = '<project xmlns="http://maven.apache.org/POM/4.0.0">{body}</project>'


def write(path, body):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(POM.format(body=body))


def git(repo, *args):
    return subprocess.run(["git", "-C", str(repo), *args], check=True, capture_output=True, text=True).stdout.strip()


class ReleaseTagTest(unittest.TestCase):

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.repo = Path(self.tmp.name)
        git(self.repo, "init", "-q", "-b", "main")
        git(self.repo, "config", "user.email", "test@example.com")
        git(self.repo, "config", "user.name", "Test")
        self.make("0.1.0-SNAPSHOT")
        self.commit()
        # Real network calls to Docker Hub are not part of a unit test; the tests of that path replace the answer
        # (DockerHubCheckTest below).
        self._real_hub = checker.docker_hub_has_tag
        checker.docker_hub_has_tag = lambda *a, **k: False
        self.addCleanup(self._restore_hub)

    def _restore_hub(self):
        checker.docker_hub_has_tag = self._real_hub

    def make(self, version, module_version=None, other_version=None):
        write(self.repo / "pom.xml",
              f"<groupId>g</groupId><artifactId>a</artifactId><version>{version}</version>"
              f"<modules><module>gateway-a</module><module>gateway-b</module></modules>")
        write(self.repo / "gateway-a/pom.xml", f"<parent><version>{module_version or version}</version></parent>")
        write(self.repo / "gateway-b/pom.xml", f"<parent><version>{other_version or version}</version></parent>")

    def commit(self, message="x"):
        git(self.repo, "add", "-A")
        git(self.repo, "commit", "-q", "-m", message)
        return git(self.repo, "rev-parse", "HEAD")

    def check(self, tag, **kwargs):
        kwargs.setdefault("main", "main")
        return checker.check(tag, self.repo, **kwargs)

    # ---- tag shape

    def test_a_tag_of_the_snapshots_line_can_be_released(self):
        self.assertEqual([], self.check("v0.1.0"))

    def test_a_prerelease_tag_of_the_snapshots_line_can_be_released(self):
        self.assertEqual([], self.check("v0.1.0-alpha.2"))

    def test_a_tag_with_no_v_is_refused(self):
        problems = self.check("0.1.0")
        self.assertTrue(any("is not v<MAJOR.MINOR.PATCH>" in p for p in problems))

    def test_a_tag_with_four_numbers_is_refused(self):
        problems = self.check("v0.1.0.1")
        self.assertTrue(any("is not v<MAJOR.MINOR.PATCH>" in p for p in problems))

    def test_a_tag_with_a_build_part_is_refused(self):
        # MAJOR.MINOR.PATCH-prerelease+build is not accepted: only a pre-release part.
        problems = self.check("v0.1.0+build.5")
        self.assertTrue(any("is not v<MAJOR.MINOR.PATCH>" in p for p in problems))

    def test_a_snapshot_tag_is_refused(self):
        problems = self.check("v0.1.0-SNAPSHOT")
        self.assertTrue(any("is a snapshot" in p for p in problems))

    # ---- the commit must be in main

    def test_the_head_commit_is_accepted(self):
        self.assertEqual([], self.check("v0.1.0", commit="HEAD"))

    def test_a_commit_not_on_main_is_refused(self):
        git(self.repo, "checkout", "-q", "-b", "other")
        write(self.repo / "gateway-a/pom.xml", "<parent><version>0.1.0-SNAPSHOT</version></parent><!-- x -->")
        other = self.commit("on another branch")
        problems = self.check("v0.1.0", commit=other)
        self.assertTrue(any("is not an ancestor of main" in p for p in problems))

    def test_a_commit_that_does_not_resolve_is_refused(self):
        problems = self.check("v0.1.0", commit="not-a-real-ref")
        self.assertTrue(any("does not resolve to a commit" in p for p in problems))

    # ---- the line of the snapshot

    def test_a_tag_on_another_line_is_refused_with_a_message_to_move_main(self):
        problems = self.check("v0.2.0")
        self.assertEqual(["the tag v0.2.0 is not on the line of the snapshot 0.1.0-SNAPSHOT: move main to 0.2.0-SNAPSHOT first"],
                          problems)

    def test_the_root_pom_not_being_a_snapshot_is_refused(self):
        self.make("0.1.0")
        self.commit()
        problems = self.check("v0.1.0")
        self.assertTrue(any("main must always carry a snapshot version" in p for p in problems))

    # ---- every module has the snapshot version

    def test_a_module_with_another_version_is_refused(self):
        self.make("0.1.0-SNAPSHOT", module_version="0.0.9-SNAPSHOT")
        self.commit()
        problems = self.check("v0.1.0")
        self.assertTrue(any("gateway-a has the version 0.0.9-SNAPSHOT" in p for p in problems))

    def test_the_last_module_with_another_version_is_refused(self):
        self.make("0.1.0-SNAPSHOT", other_version="0.1.1-SNAPSHOT")
        self.commit()
        problems = self.check("v0.1.0")
        self.assertTrue(any("gateway-b has the version 0.1.1-SNAPSHOT" in p for p in problems))

    # ---- no tag of this name at a different commit

    def test_no_existing_tag_of_this_name_is_fine(self):
        self.assertEqual([], self.check("v0.1.0"))

    def test_a_tag_already_at_the_same_commit_is_fine(self):
        # Made by hand on GitHub's release page before the workflow ran, or checked again after tagging.
        head = git(self.repo, "rev-parse", "HEAD")
        git(self.repo, "tag", "v0.1.0", head)
        self.assertEqual([], self.check("v0.1.0", commit=head))

    def test_a_tag_already_at_a_different_commit_is_refused(self):
        first = git(self.repo, "rev-parse", "HEAD")
        git(self.repo, "tag", "v0.1.0", first)
        write(self.repo / "gateway-a/pom.xml", "<parent><version>0.1.0-SNAPSHOT</version></parent><!-- y -->")
        second = self.commit("second")
        problems = self.check("v0.1.0", commit=second)
        self.assertTrue(any(f"already exists, at commit {first}" in p for p in problems))

    # ---- every problem is reported, not only the first

    def test_every_problem_is_reported_not_only_the_first(self):
        self.make("0.1.0", module_version="0.0.9", other_version="0.0.8")
        self.commit()
        problems = self.check("v9")
        # tag shape, not-a-snapshot root, gateway-a mismatch, gateway-b mismatch: 4
        self.assertEqual(4, len(problems))

    def test_the_command_line_exit_code_follows_the_problems(self):
        self.assertEqual(0, checker.main(["--repo", str(self.repo), "--main", "main", "v0.1.0"]))
        self.assertEqual(1, checker.main(["--repo", str(self.repo), "--main", "main", "v9"]))


class DockerHubCheckTest(unittest.TestCase):
    """The three answers about the image: there, not there, could not be asked; and what is asked, against a stand-in."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.repo = Path(self.tmp.name)
        git(self.repo, "init", "-q", "-b", "main")
        git(self.repo, "config", "user.email", "test@example.com")
        git(self.repo, "config", "user.name", "Test")
        write(self.repo / "pom.xml",
              "<groupId>g</groupId><artifactId>a</artifactId><version>0.1.0-SNAPSHOT</version>"
              "<modules><module>gateway-a</module></modules>")
        write(self.repo / "gateway-a/pom.xml", "<parent><version>0.1.0-SNAPSHOT</version></parent>")
        git(self.repo, "add", "-A")
        git(self.repo, "commit", "-q", "-m", "x")
        self._real = checker.docker_hub_has_tag, checker.DOCKER_HUB
        self.addCleanup(self._restore)

    def _restore(self):
        checker.docker_hub_has_tag, checker.DOCKER_HUB = self._real

    def test_an_image_already_on_docker_hub_is_refused(self):
        checker.docker_hub_has_tag = lambda *a, **k: True
        self.assertEqual(["the image generativearchitects/slay400:0.1.0 is already on Docker Hub"],
                         checker.check("v0.1.0", self.repo, main="main"))

    def test_an_image_not_on_docker_hub_has_no_problem(self):
        checker.docker_hub_has_tag = lambda *a, **k: False
        self.assertEqual([], checker.check("v0.1.0", self.repo, main="main"))

    def test_docker_hub_that_cannot_be_asked_refuses_the_tag(self):
        checker.docker_hub_has_tag = lambda *a, **k: None
        problems = checker.check("v0.1.0", self.repo, main="main")
        self.assertEqual(1, len(problems))
        self.assertIn("could not be asked", problems[0])
        self.assertEqual(1, checker.main(["--repo", str(self.repo), "--main", "main", "v0.1.0"]))

    def run_with_the_option(self, tag="v0.1.0"):
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            code = checker.main(["--repo", str(self.repo), "--main", "main", "--warn-if-docker-hub-unreachable", tag])
        return code, out.getvalue()

    def test_with_the_option_docker_hub_that_cannot_be_asked_is_a_warning(self):
        checker.docker_hub_has_tag = lambda *a, **k: None
        code, out = self.run_with_the_option()
        self.assertEqual(0, code)
        self.assertIn("::warning::Docker Hub could not be asked whether generativearchitects/slay400:0.1.0", out)
        self.assertIn("OK: the tag v0.1.0 can be released", out)

    def test_with_the_option_an_image_that_is_there_is_still_refused(self):
        checker.docker_hub_has_tag = lambda *a, **k: True
        code, out = self.run_with_the_option()
        self.assertEqual(1, code)
        self.assertIn("is already on Docker Hub", out)

    def test_with_the_option_every_other_rule_still_refuses(self):
        checker.docker_hub_has_tag = lambda *a, **k: None
        code, out = self.run_with_the_option("v0.2.0")
        self.assertEqual(1, code)
        self.assertIn("is not on the line of the snapshot", out)

    def test_only_the_build_workflow_passes_the_option(self):
        workflows = REPO / ".github" / "workflows"
        passing = sorted(p.name for p in workflows.glob("*.yml")
                         if "--warn-if-docker-hub-unreachable" in p.read_text(encoding="utf-8"))
        self.assertEqual(["build.yml"], passing)

    def test_a_tag_that_is_not_a_release_asks_nothing(self):
        asked = []
        checker.docker_hub_has_tag = lambda *a, **k: asked.append(a)
        checker.check("v9", self.repo, main="main")
        self.assertEqual([], asked)

    def ask(self, status):
        """What docker_hub_has_tag answers when the stand-in answers status, and what it was asked."""
        seen = []

        class Handler(BaseHTTPRequestHandler):
            def do_GET(self):
                seen.append((self.path, self.headers.get("Authorization")))
                self.send_response(status)
                self.send_header("Content-Length", "0")
                self.end_headers()

            def log_message(self, *args):
                pass

        server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            checker.DOCKER_HUB = f"http://127.0.0.1:{server.server_address[1]}/v2/repositories"
            answer = checker.docker_hub_has_tag(checker.IMAGE, "0.1.0-alpha.1")
        finally:
            server.shutdown()
            server.server_close()
        return answer, seen

    def test_the_tag_of_the_image_is_asked_without_credentials(self):
        answer, seen = self.ask(200)
        self.assertIs(True, answer)
        self.assertEqual([("/v2/repositories/generativearchitects/slay400/tags/0.1.0-alpha.1", None)], seen)

    def test_not_found_means_the_tag_is_not_there(self):
        self.assertIs(False, self.ask(404)[0])

    def test_any_other_answer_means_it_could_not_be_asked(self):
        for status in (204, 401, 429, 500):
            with self.subTest(status=status):
                self.assertIsNone(self.ask(status)[0])

    def test_nobody_listening_means_it_could_not_be_asked(self):
        checker.DOCKER_HUB = "http://127.0.0.1:9/v2/repositories"
        self.assertIsNone(checker.docker_hub_has_tag(checker.IMAGE, "0.1.0", timeout=2))


class RealRepositoryTest(unittest.TestCase):
    """This repository's own main: every module shares the root's snapshot version, and HEAD is (trivially) its
    own ancestor, so the shape/line/module checks can be run against the real thing."""

    def setUp(self):
        self._real_hub = checker.docker_hub_has_tag
        checker.docker_hub_has_tag = lambda *a, **k: False
        self.addCleanup(self._restore)

    def _restore(self):
        checker.docker_hub_has_tag = self._real_hub

    def test_every_module_of_this_repository_has_the_snapshot_version_of_the_root_pom(self):
        root = checker.ET.parse(REPO / "pom.xml").getroot()
        snapshot = checker._text(root, "version")
        self.assertTrue(snapshot.endswith("-SNAPSHOT"), f"expected main to carry a snapshot version, got {snapshot}")
        line = snapshot[: -len("-SNAPSHOT")]
        problems = checker.check(f"v{line}", REPO, commit="HEAD", main="HEAD")
        self.assertEqual([], [p for p in problems if "has the version" in p or "is not on the line" in p])


if __name__ == "__main__":
    unittest.main()
