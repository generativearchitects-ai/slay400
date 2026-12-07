#!/usr/bin/env python3
"""Tests of check_line_ends.py on small archives made for each test. Run with: python3 -m unittest discover -s ci -p 'test_*.py'"""
import contextlib
import io
import tarfile
import tempfile
import unittest
import zipfile
from pathlib import Path

import check_line_ends as checker


class LineEndsTest(unittest.TestCase):

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)

    def archives(self, entries):
        folder = Path(self.tmp.name)
        zipped, tarred = str(folder / "a.zip"), str(folder / "a.tar.gz")
        with zipfile.ZipFile(zipped, "w") as z:
            for name, data in entries.items():
                z.writestr(name, data)
        with tarfile.open(tarred, "w:gz") as t:
            for name, data in entries.items():
                info = tarfile.TarInfo(name)
                info.size = len(data)
                t.addfile(info, io.BytesIO(data))
        return zipped, tarred

    def run_main(self, entries):
        results = []
        for archive in self.archives(entries):
            out = io.StringIO()
            with contextlib.redirect_stdout(out):
                results.append((checker.main([archive]), out.getvalue()))
        return results

    def test_line_feeds_crlf_batch_files_and_any_jar_pass(self):
        for code, _ in self.run_main({"x/VERSION": b"1\n", "x/bom.json": b"{\n}", "x/bin/a.cmd": b"@echo off\r\n",
                                      "x/lib/a.jar": b"\r\n\r"}):
            self.assertEqual(0, code)

    def test_a_carriage_return_in_a_text_file_fails_and_names_it(self):
        for code, out in self.run_main({"x/bom.json": b"{\r\n}"}):
            self.assertEqual(1, code)
            self.assertIn("x/bom.json holds a carriage return", out)

    def test_a_batch_file_with_a_line_feed_alone_fails(self):
        for data in (b"@echo off\n", b"a\r\nb\n", b"a\rb\r\n"):
            for code, out in self.run_main({"x/bin/a.cmd": data}):
                self.assertEqual(1, code)
                self.assertIn("is not CRLF throughout", out)

    def test_an_archive_without_a_text_file_and_no_archive_at_all_fail(self):
        for code, _ in self.run_main({"x/lib/a.jar": b"x"}):
            self.assertEqual(1, code)
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(1, checker.main([]))


if __name__ == "__main__":
    unittest.main()
