#!/usr/bin/env python3
"""Reports of the vulnerability scans (gateway kickoff 17, decision 177). Reads Grype JSON; writes nothing but the report.

  vuln_scan.py report --newest VERSION --exceptions FILE --markdown OUT.md --summary OUT.json DIR...
      DIR is one release as written by ci/scan-release.sh. Exit 1 when the newest release has a high or critical finding with
      a fix (rule 3), after exceptions. Other releases and lower severities never fail.
  vuln_scan.py compare --exceptions FILE --base DIR --head DIR
      DIR holds Grype JSON files (*.json). Exit 1 when head has a high or critical finding with a fix that base does not (rule 4).
  vuln_scan.py exceptions FILE
      Exit 1 when an exception has no identifier, no reason or no valid date (rule 5).

Tool output is data: nothing read from a scan is ever executed or interpreted as an instruction here.
"""
import argparse
import datetime
import glob
import json
import os
import sys

SEVERITIES = ["Critical", "High", "Medium", "Low", "Negligible", "Unknown"]
GATE = ("Critical", "High")
LIB_PATH = "/opt/slay400/"


def today():
    return datetime.date.fromisoformat(os.environ.get("VULN_TODAY", datetime.date.today().isoformat()))


# --- exceptions ---------------------------------------------------------------------------------------------------------------
def load_exceptions(path):
    """Returns (active identifiers, problems). A file that does not exist is an empty list."""
    if not path or not os.path.exists(path):
        return set(), []
    problems, active = [], set()
    try:
        data = json.load(open(path, encoding="utf-8"))
        entries = data["exceptions"]
        if not isinstance(entries, list):
            raise ValueError("exceptions must be a list")
    except (ValueError, KeyError, OSError) as e:
        return set(), [f"{path}: not a file of the form {{\"exceptions\": [...]}} ({e})"]
    for i, e in enumerate(entries, 1):
        where = f"{path}: exception {i}"
        if not isinstance(e, dict):
            problems.append(f"{where}: not an object")
            continue
        ident = str(e.get("id", "")).strip()
        reason = str(e.get("reason", "")).strip()
        until = e.get("until")
        if not ident:
            problems.append(f"{where}: no id")
        if not reason:
            problems.append(f"{where} ({ident or '?'}): no reason")
        try:
            end = datetime.date.fromisoformat(str(until))
        except ValueError:
            problems.append(f"{where} ({ident or '?'}): 'until' is not a date (YYYY-MM-DD)")
            continue
        if ident and reason and end >= today():
            active.add(ident)
    return active, problems


# --- matches ------------------------------------------------------------------------------------------------------------------
def matches(path):
    with open(path, encoding="utf-8") as f:
        return json.load(f).get("matches", [])


def key(m):
    return (m["vulnerability"]["id"], m["artifact"]["name"], m["artifact"]["type"])


def fixed(m):
    return m["vulnerability"].get("fix", {}).get("state") == "fixed"


def fix_versions(m):
    return ",".join(m["vulnerability"].get("fix", {}).get("versions") or [])


def is_library(m):
    return any((loc.get("path") or "").startswith(LIB_PATH) for loc in m["artifact"].get("locations") or [])


def counts(ms):
    c = {s: [0, 0] for s in SEVERITIES}  # [all, with a fix]
    for m in ms:
        s = m["vulnerability"].get("severity") or "Unknown"
        c.setdefault(s, [0, 0])
        c[s][0] += 1
        c[s][1] += 1 if fixed(m) else 0
    return c


def fmt(c):
    return " | ".join(f"{c[s][0]} ({c[s][1]})" for s in SEVERITIES)


def gate(ms, exempt):
    return [m for m in ms if m["vulnerability"].get("severity") in GATE and fixed(m) and m["vulnerability"]["id"] not in exempt]


def listing(ms, limit=None):
    unique = {(m["vulnerability"].get("severity"), key(m), m["artifact"]["version"]): m for m in ms}
    rows = sorted(unique.values(), key=lambda m: (SEVERITIES.index(m["vulnerability"].get("severity", "Unknown")), key(m)))
    lines = ["| Severity | Identifier | Package | Version | Fixed in | Found by |", "|---|---|---|---|---|---|"]
    for m in rows[:limit]:
        a = m["artifact"]
        lines.append(f"| {m['vulnerability'].get('severity')} | {m['vulnerability']['id']} | {a['name']} | {a['version']} | "
                     f"{fix_versions(m) or '-'} | {a['type']} |")
    if limit and len(rows) > limit:
        lines.append(f"| ... | {len(rows) - limit} more | | | | |")
    return lines


# --- the report ---------------------------------------------------------------------------------------------------------------
def release(dirname, exempt):
    meta = json.load(open(os.path.join(dirname, "meta.json"), encoding="utf-8"))
    r = {"meta": meta, "archives": {}, "image": {}, "gate": [], "gate_ids": []}
    for name in ("archive-tar", "archive-zip", "sbom"):
        p = os.path.join(dirname, name + ".json")
        if os.path.exists(p):
            r["archives"][name] = matches(p)
    for arch in ("amd64", "arm64"):
        p = os.path.join(dirname, f"image-{arch}.json")
        if not os.path.exists(p):
            continue
        ms = matches(p)
        newest = os.path.join(dirname, f"base-{arch}.json")
        newest_keys = {key(m) for m in matches(newest)} if os.path.exists(newest) else None
        libs = [m for m in ms if is_library(m)]
        base = [m for m in ms if not is_library(m)]
        # A base finding "has a fix" when the newest image of the same base line no longer has it. Where that cannot be
        # established (no newest scan), the fixed version that the distribution publishes counts.
        if newest_keys is None:
            firm, distro_only = [m for m in base if fixed(m)], []
        else:
            firm = [m for m in base if fixed(m) and key(m) not in newest_keys]
            distro_only = [m for m in base if fixed(m) and key(m) in newest_keys]
        r["image"][arch] = {"libraries": libs, "base": base, "firm": firm, "distro_only": distro_only,
                            "compared": newest_keys is not None}
    gated = []
    for ms in r["archives"].values():
        gated += gate(ms, exempt)
    for img in r["image"].values():
        gated += gate(img["libraries"], exempt) + gate(img["firm"], exempt)
    r["gate"] = gated
    r["gate_ids"] = sorted({m["vulnerability"]["id"] for m in gated})
    return r


def render(r, newest):
    meta = r["meta"]
    v = meta["version"]
    out = [f"## {v}" + (" (newest)" if v == newest else ""), ""]
    out.append(f"Tool: {meta.get('tool')} {meta.get('toolVersion')}. Database built: {meta.get('database')}.")
    if meta.get("notes"):
        out += ["", "**Not scanned or not compared:**"] + [f"- {n}" for n in meta["notes"]]
    out += ["", "Counts are `all (with a fix)` for: Critical | High | Medium | Low | Negligible | Unknown.", ""]
    out += ["### Archives (the gateway's libraries)", ""]
    if not r["archives"]:
        out.append("Not scanned.")
    for name, ms in r["archives"].items():
        out.append(f"- `{name}`: {len(ms)} findings. {fmt(counts(ms))}")
    out += ["", "### Image", "", f"Index digest: `{meta.get('indexDigest')}`", ""]
    for arch in ("amd64", "arm64"):
        out.append(f"- linux/{arch}: `{meta.get('platformDigests', {}).get(arch)}`")
    for arch, img in r["image"].items():
        out += ["", f"#### linux/{arch}", ""]
        out.append(f"- **Gateway libraries** (under `{LIB_PATH}`): {len(img['libraries'])} findings. {fmt(counts(img['libraries']))}")
        out.append(f"- **Base image** (operating system and Java runtime): {len(img['base'])} findings. {fmt(counts(img['base']))}")
        if img["compared"]:
            hc = lambda ms: sum(1 for m in ms if m["vulnerability"].get("severity") in GATE)
            out.append(f"  - high or critical with a fix, gone in the newest `{meta.get('baseLine')}` "
                       f"(`{meta.get('newestBaseDigest')}`): {hc(img['firm'])}; with a fix in the distribution but still in it: "
                       f"{hc(img['distro_only'])}")
        else:
            out.append("  - not compared with a newer base digest; the fixed version of the distribution counts")
    out += ["", "### Findings that fail the build (high or critical, with a fix, after exceptions)", ""]
    out += listing(r["gate"], 60) if r["gate"] else ["None."]
    out += ["", "JT400 (JTOpen) is in no archive and no image (decision 143) and is not scanned. Its own advisories are on "
            "the project's page at https://github.com/IBM/JTOpen/security/advisories.", ""]
    return out


def cmd_report(a):
    exempt, problems = load_exceptions(a.exceptions)
    if problems:
        print("\n".join(problems), file=sys.stderr)
        return 1
    rels = sorted((release(d, exempt) for d in a.dirs), key=lambda r: r["meta"]["version"])
    md = ["# Vulnerability scan of the released gateway", ""]
    md.append(f"Date: {today()}. Exceptions applied: {', '.join(sorted(exempt)) or 'none'}. "
              "A finding is counted from the published archives and the published image, never from a rebuilt tag.")
    md.append("")
    summary = {"newest": a.newest, "releases": {}}
    for r in sorted(rels, key=lambda r: r["meta"]["version"], reverse=True):
        md += render(r, a.newest)
        summary["releases"][r["meta"]["version"]] = {"gate": r["gate_ids"], "meta": r["meta"]}
    open(a.markdown, "w", encoding="utf-8").write("\n".join(md) + "\n")
    json.dump(summary, open(a.summary, "w"), indent=2)
    newest = next((r for r in rels if r["meta"]["version"] == a.newest), None)
    if newest is None:
        print(f"the newest release {a.newest} was not scanned at all", file=sys.stderr)
        return 1
    if newest["gate"]:
        print(f"{a.newest}: {len(newest['gate_ids'])} high or critical identifiers with a fix: {', '.join(newest['gate_ids'][:20])}",
              file=sys.stderr)
        return 1
    return 0


def cmd_compare(a):
    exempt, problems = load_exceptions(a.exceptions)
    if problems:
        print("\n".join(problems), file=sys.stderr)
        return 1
    def collect(d):
        ms = []
        for p in sorted(glob.glob(os.path.join(d, "*.json"))):
            ms += matches(p)
        return ms
    base = {key(m) for m in collect(a.base)}
    new = [m for m in gate(collect(a.head), exempt) if key(m) not in base]
    for line in listing(new, 60):
        print(line)
    return 1 if new else 0


def cmd_exceptions(a):
    _, problems = load_exceptions(a.file)
    print("\n".join(problems) if problems else "exceptions: ok")
    return 1 if problems else 0


def main(argv=None):
    p = argparse.ArgumentParser()
    sub = p.add_subparsers(dest="cmd", required=True)
    r = sub.add_parser("report")
    r.add_argument("--newest", required=True)
    r.add_argument("--exceptions")
    r.add_argument("--markdown", required=True)
    r.add_argument("--summary", required=True)
    r.add_argument("dirs", nargs="+")
    c = sub.add_parser("compare")
    c.add_argument("--exceptions")
    c.add_argument("--base", required=True)
    c.add_argument("--head", required=True)
    e = sub.add_parser("exceptions")
    e.add_argument("file")
    a = p.parse_args(argv)
    return {"report": cmd_report, "compare": cmd_compare, "exceptions": cmd_exceptions}[a.cmd](a)


if __name__ == "__main__":
    sys.exit(main())
