#!/usr/bin/env python3
"""Checks the line ends of the text files in the distribution archives (gateway kickoff 13, decision 162): every file but
the jars has line feeds only, on whatever system built the archive; a *.cmd file has CRLF only.

Usage: check_line_ends.py ARCHIVE...   (.tar.gz or .zip)
Needs Python 3 only. Exit code 0: as it should be; 1: the files that are not, one per line.
"""
import sys
import tarfile
import zipfile


def files(archive):
    """(name, bytes) of every file of the archive."""
    if archive.endswith(".zip"):
        with zipfile.ZipFile(archive) as z:
            for info in z.infolist():
                if not info.is_dir():
                    yield info.filename, z.read(info)
    else:
        with tarfile.open(archive) as t:
            for member in t.getmembers():
                if member.isfile():
                    yield member.name, t.extractfile(member).read()


def problems(archive):
    found, looked = [], 0
    for name, data in files(archive):
        if name.endswith(".jar"):
            continue
        looked += 1
        crlf, lf = data.count(b"\r\n"), data.count(b"\n")
        if name.endswith(".cmd"):
            if crlf != lf or data.count(b"\r") != crlf:
                found.append(f"{archive}: {name} is not CRLF throughout")
        elif b"\r" in data:
            found.append(f"{archive}: {name} holds a carriage return")
    if looked == 0:
        found.append(f"{archive}: no text file found")
    return found, looked


def main(argv):
    if not argv:
        print("usage: check_line_ends.py ARCHIVE...")
        return 1
    bad = []
    for archive in argv:
        found, looked = problems(archive)
        print(f"{archive}: {looked} text files looked at")
        bad += found
    for problem in bad:
        print("FAIL: " + problem)
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
