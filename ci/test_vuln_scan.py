"""Tests of ci/vuln_scan.py with invented findings. No scanner and no network."""
import json
import os
import re
import tempfile
import unittest

import vuln_scan

HERE = os.path.dirname(os.path.abspath(__file__))


def match(ident, name, severity, fix=None, path="/usr/lib/x", typ="deb", version="1.0"):
    return {"vulnerability": {"id": ident, "severity": severity,
                              "fix": {"state": "fixed" if fix else "not-fixed", "versions": [fix] if fix else []}},
            "artifact": {"name": name, "version": version, "type": typ, "locations": [{"path": path}]}}


def write(path, ms):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    json.dump({"matches": ms}, open(path, "w"))


class Exceptions(unittest.TestCase):
    def check(self, entries):
        with tempfile.TemporaryDirectory() as d:
            p = os.path.join(d, "e.json")
            json.dump({"exceptions": entries}, open(p, "w"))
            return vuln_scan.load_exceptions(p)

    def test_complete_exception_is_active(self):
        active, problems = self.check([{"id": "CVE-0000-0001", "reason": "not reachable: the code is never called", "until": "2099-01-01"}])
        self.assertEqual(({"CVE-0000-0001"}, []), (active, problems))

    def test_without_reason_or_date_fails(self):
        _, p1 = self.check([{"id": "CVE-0000-0001", "until": "2099-01-01"}])
        _, p2 = self.check([{"id": "CVE-0000-0001", "reason": "x"}])
        self.assertTrue(p1 and p2)

    def test_expired_exception_counts_again(self):
        active, problems = self.check([{"id": "CVE-0000-0001", "reason": "x", "until": "2000-01-01"}])
        self.assertEqual((set(), []), (active, problems))

    def test_missing_file_is_empty(self):
        self.assertEqual((set(), []), vuln_scan.load_exceptions("/nonexistent/e.json"))


class Compare(unittest.TestCase):
    def run_compare(self, base, head, exceptions=None):
        with tempfile.TemporaryDirectory() as d:
            write(os.path.join(d, "base", "image.json"), base)
            write(os.path.join(d, "head", "image.json"), head)
            args = ["compare", "--base", os.path.join(d, "base"), "--head", os.path.join(d, "head")]
            if exceptions:
                p = os.path.join(d, "e.json")
                json.dump({"exceptions": exceptions}, open(p, "w"))
                args += ["--exceptions", p]
            return vuln_scan.main(args)

    # An invented dependency with an invented high finding that has a fix: the check refuses it without any real library.
    new = match("CVE-0000-0002", "invented-lib", "High", fix="2.0", path="/opt/slay400/lib/invented-lib-1.0.jar", typ="java-archive")

    def test_new_high_finding_with_fix_is_refused(self):
        self.assertEqual(1, self.run_compare([], [self.new]))

    def test_finding_the_base_already_has_is_not(self):
        self.assertEqual(0, self.run_compare([self.new], [self.new]))

    def test_without_a_fix_or_lower_severity_is_not(self):
        self.assertEqual(0, self.run_compare([], [match("CVE-0000-0003", "a", "High"), match("CVE-0000-0004", "b", "Medium", fix="2")]))

    def test_exception_sets_it_aside(self):
        ex = [{"id": "CVE-0000-0002", "reason": "not reachable", "until": "2099-01-01"}]
        self.assertEqual(0, self.run_compare([], [self.new], ex))


class Report(unittest.TestCase):
    def release(self, d, version, image, base_new):
        r = os.path.join(d, version)
        write(os.path.join(r, "archive-tar.json"), [])
        write(os.path.join(r, "image-amd64.json"), image)
        if base_new is not None:
            write(os.path.join(r, "base-amd64.json"), base_new)
        json.dump({"version": version, "tool": "grype", "toolVersion": "x", "database": "d", "platformDigests": {},
                   "notes": []}, open(os.path.join(r, "meta.json"), "w"))
        return r

    def run_report(self, image, base_new, newest="1.0.0", older=None):
        with tempfile.TemporaryDirectory() as d:
            dirs = [self.release(d, newest, image, base_new)]
            if older is not None:
                dirs.append(self.release(d, "0.9.0", older, base_new))
            return vuln_scan.main(["report", "--newest", newest, "--markdown", os.path.join(d, "r.md"),
                                   "--summary", os.path.join(d, "s.json")] + dirs)

    lib = match("CVE-0000-0005", "lib", "Critical", fix="9", path="/opt/slay400/lib/lib.jar", typ="java-archive")
    base = match("CVE-0000-0006", "libc6", "High", fix="2.1")

    def test_library_finding_with_fix_is_red(self):
        self.assertEqual(1, self.run_report([self.lib], []))

    def test_base_finding_fixed_by_a_newer_digest_is_red(self):
        self.assertEqual(1, self.run_report([self.base], []))

    def test_base_finding_the_newest_digest_still_has_is_not(self):
        self.assertEqual(0, self.run_report([self.base], [self.base]))

    def test_older_release_never_fails(self):
        self.assertEqual(0, self.run_report([], [], older=[self.lib]))

    def test_libraries_and_base_are_kept_apart(self):
        self.assertTrue(vuln_scan.is_library(self.lib))
        self.assertFalse(vuln_scan.is_library(self.base))


class Scripts(unittest.TestCase):
    def test_base_line_of_the_scan_is_the_one_of_the_dockerfile(self):
        dockerfile = open(os.path.join(HERE, "..", "Dockerfile"), encoding="utf-8").read()
        line = re.search(r"^FROM (eclipse-temurin):\d+\.\d+\.\d+_\d+-(jre-noble)@sha256:", dockerfile, re.M)
        scan = open(os.path.join(HERE, "scan-release.sh"), encoding="utf-8").read()
        self.assertIsNotNone(line)
        self.assertIn(f'base_line="{line.group(1)}:21-{line.group(2)}"', scan)


if __name__ == "__main__":
    unittest.main()
