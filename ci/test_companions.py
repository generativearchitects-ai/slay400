# SPDX-License-Identifier: Apache-2.0
"""What can be checked about companions/ without Docker (gateway kickoff 18): the rules of the brief as tests, so that
a later change cannot break them silently. The job `companions` proves the rest, by starting every profile.

Run with: python3 -m unittest discover -s ci -p 'test_*.py'
"""
import json
import re
import sys
import unittest
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(Path(__file__).resolve().parent))
import companions_digests  # noqa: E402
import companions_steps  # noqa: E402

COMPANIONS = REPO / "companions"
COMPOSE = (COMPANIONS / "compose.yaml").read_text(encoding="utf-8")
METRICS_REFERENCE = (REPO / "docs" / "reference" / "metrics" / "index.md").read_text(encoding="utf-8")
DIGEST = re.compile(r"@sha256:[0-9a-f]{64}$")


def services() -> dict[str, str]:
    """service name -> its block of the Compose file (a small reader: the file keeps to the simple shape)."""
    found, name, lines = {}, None, []
    in_services = False
    for line in COMPOSE.splitlines():
        if line.startswith("services:"):
            in_services = True
            continue
        if not in_services:
            continue
        m = re.match(r"^  ([a-z][a-z0-9-]*):\s*$", line)
        if m:
            if name:
                found[name] = "\n".join(lines)
            name, lines = m.group(1), []
        elif name:
            lines.append(line)
    if name:
        found[name] = "\n".join(lines)
    return found


def field(block: str, key: str) -> str:
    m = re.search(rf"^    {key}:\s*(.*?)\s*$", block, re.MULTILINE)
    return m.group(1) if m else ""


class TheComposeFile(unittest.TestCase):
    def test_the_profiles_are_those_of_the_brief(self):
        by_profile: dict[str, set[str]] = {}
        for name, block in services().items():
            profiles = re.findall(r"[a-z]+", field(block, "profiles"))
            self.assertTrue(profiles, f"{name} is in no profile: it would start with every profile")
            for profile in profiles:
                by_profile.setdefault(profile, set()).add(name)
        self.assertEqual(by_profile["apis"], {"gateway", "proxy", "swagger-ui"})
        self.assertEqual(by_profile["metrics"], {"gateway", "proxy", "prometheus", "grafana"})
        self.assertEqual(by_profile["logs"], {"gateway", "proxy", "alloy", "loki", "grafana"})

    def test_every_image_but_the_gateways_is_pinned_by_digest_with_its_version_and_licence_beside_it(self):
        for name, block in services().items():
            image = field(block, "image")
            self.assertTrue(image, f"{name} has no image")
            if name == "gateway":
                # The reader's variable, set once (decisions 163 and 176): required, so that it is never guessed.
                self.assertTrue(image.startswith('"generativearchitects/slay400:${SLAY400_VERSION:?'), image)
                continue
            self.assertRegex(image.split(" #")[0], r"^[a-z0-9./-]+:[A-Za-z0-9._-]+@sha256:[0-9a-f]{64}$", f"{name}: {image}")
        for line in COMPOSE.splitlines():
            if re.match(r"^\s+image: ", line) and "SLAY400_VERSION" not in line:
                self.assertNotRegex(line, r"(:latest|:main|:nightly)\b")
        # The version and the licence are named in the comment above each service.
        for name, licence in [("proxy", "BSD-2-Clause"), ("swagger-ui", "Apache-2.0"), ("prometheus", "Apache-2.0"),
                              ("alloy", "Apache-2.0"), ("loki", "AGPL-3.0"), ("grafana", "AGPL-3.0")]:
            index = COMPOSE.index(f"\n  {name}:\n")
            comment = COMPOSE[:index].rstrip().splitlines()
            above = []
            for line in reversed(comment):
                if not line.lstrip().startswith("#"):
                    break
                above.append(line)
            text = " ".join(above)
            self.assertIn(licence, text, f"{name}: the comment above it does not name {licence}")
            self.assertRegex(text, r"\bv?\d+\.\d+(\.\d+)?\b", f"{name}: no version in the comment above it")

    def test_every_published_port_is_on_the_local_address_only(self):
        ports = re.findall(r'^\s+- "([^"]+)"\s*$', COMPOSE, re.MULTILINE)
        published = [p for p in ports if re.fullmatch(r"[0-9.:]+:\d+:\d+", p) or re.fullmatch(r"\d+:\d+", p)]
        self.assertTrue(published)
        for port in published:
            self.assertTrue(port.startswith("127.0.0.1:"), f"{port} is not bound to 127.0.0.1")
        self.assertNotIn("0.0.0.0", COMPOSE.replace("0.0.0.0 in the", ""))
        # Neither port of the gateway is published, and nothing but the proxy publishes 8080.
        self.assertEqual(field(services()["gateway"], "ports"), "")
        self.assertIn("ports:", services()["proxy"])

    def test_no_password_in_the_repository_and_grafana_needs_one(self):
        grafana = services()["grafana"]
        self.assertIn('GF_SECURITY_ADMIN_PASSWORD: "${GRAFANA_ADMIN_PASSWORD:?', grafana)
        self.assertIn('GF_AUTH_ANONYMOUS_ENABLED: "false"', grafana)
        for path in COMPANIONS.rglob("*"):
            if not path.is_file() or path.suffix in (".png", ".gitkeep"):
                continue
            text = path.read_text(encoding="utf-8", errors="ignore")
            for m in re.finditer(r"(?i)(password|passwd|secret|token)\w*\s*[:=]\s*(\S+)", text):
                value = m.group(2).strip("\"'")
                ok = value.startswith("${") or value in ("", "admin") and "ADMIN_USER" in m.group(0).upper() or value.lower().startswith("choose")
                self.assertTrue(ok or "GRAFANA_ADMIN_PASSWORD" in value or value.startswith("<"),
                                f"{path.relative_to(REPO)}: {m.group(0)[:60]!r} looks like a password in the repository")

    def test_the_docker_socket_is_read_only_and_in_the_collector_only(self):
        for name, block in services().items():
            if name == "alloy":
                self.assertIn("/var/run/docker.sock:/var/run/docker.sock:ro", block)
            else:
                self.assertNotIn("docker.sock", block, f"{name} must not see the Docker socket")

    def test_the_gateways_version_is_set_once_by_the_reader(self):
        self.assertEqual(COMPOSE.count("${SLAY400_VERSION"), 1)
        self.assertEqual(len(re.findall(r'image: "generativearchitects/slay400:', COMPOSE)), 1)


class TheFiles(unittest.TestCase):
    def test_every_file_is_an_example_for_people_to_copy_under_apache_2_0(self):
        files = [p for p in COMPANIONS.rglob("*") if p.is_file() and p.name != ".gitkeep"]
        self.assertGreaterEqual(len(files), 10)
        for path in files:
            if path.suffix == ".md":
                continue  # the README says it in words
            head = "\n".join(path.read_text(encoding="utf-8").splitlines()[:6]) if path.suffix != ".json" else path.read_text(encoding="utf-8")[:2000]
            self.assertIn("SPDX-License-Identifier: Apache-2.0", head, f"{path.relative_to(REPO)} has no SPDX header")
        readme = (COMPANIONS / "README.md").read_text(encoding="utf-8")
        self.assertIn("Apache License 2.0", readme)
        self.assertIn("evaluation", readme.lower())

    def test_the_readme_lists_every_image_with_its_digest_and_licence(self):
        readme = (COMPANIONS / "README.md").read_text(encoding="utf-8")
        top = readme.split("\n## ")[0]
        self.assertIn("not for production", top.lower())
        for name, tag, digest in companions_digests.pins(COMPOSE):
            row = next((line for line in readme.splitlines() if digest in line), None)
            self.assertIsNotNone(row, f"the README does not list {name}:{tag} with its digest")
            self.assertIn(tag, row)
            self.assertRegex(row, r"Apache-2\.0|AGPL-3\.0|BSD-2-Clause")
        self.assertIn("AGPL-3.0", readme)
        self.assertRegex(readme, r"(?i)only names|does not hold")

    def test_the_gateway_is_not_changed_and_its_image_is_not_built_here(self):
        self.assertNotIn("build:", COMPOSE)


class TheDashboards(unittest.TestCase):
    # Every metric of the reference: those of the gateway and the process and JVM metrics under the names of Prometheus clients
    # for Java (gateway kickoff 19).
    catalogue = set(re.findall(r"^\| `((?:rpgapi|process|jvm)_[a-z0-9_]+)` \|", METRICS_REFERENCE, re.MULTILINE))

    def dashboards(self):
        return {p.name: json.loads(p.read_text(encoding="utf-8")) for p in (COMPANIONS / "grafana" / "dashboards").glob("*.json")}

    def test_the_catalogue_was_read(self):
        self.assertIn("rpgapi_requests_total", self.catalogue)
        self.assertGreaterEqual(len(self.catalogue), 10)

    def test_every_metric_of_the_dashboard_is_in_the_metrics_reference(self):
        used: set[str] = set()
        for name, dashboard in self.dashboards().items():
            if "metrics" not in name:
                continue
            for panel in dashboard["panels"]:
                if panel["type"] == "row":
                    continue
                metrics = set()
                for target in panel["targets"]:
                    for found in re.findall(r"\b(?:rpgapi|process|jvm)_[a-z0-9_]+", target["expr"]):
                        base = re.sub(r"_(bucket|sum|count)$", "", found)
                        # _bucket, _sum and _count are the series of a histogram of the reference, nothing else.
                        metric = base if base in self.catalogue else found
                        self.assertIn(metric, self.catalogue, f"{name}: {found} is not in the metrics reference")
                        metrics.add(metric)
                self.assertTrue(metrics, f"{name}: panel {panel['title']!r} shows no metric")
                # Each panel names the metric it shows.
                self.assertTrue(any(m in panel["title"] for m in metrics), f"panel {panel['title']!r} does not name its metric")
                used |= metrics
        # The panels of kickoff 18: requests and their rate by status, duration percentiles, backend calls and their duration,
        # in flight, pool connections, reloads, bundles, readiness, certificate expiry. And those of gateway kickoff 19: the
        # version, the uptime, the heap, the time in garbage collection, the threads, the file descriptors, the CPU, the sizes
        # of requests and answers and the duration of the last reload.
        self.assertEqual(used, {"rpgapi_requests_total", "rpgapi_request_duration_seconds", "rpgapi_backend_calls_total",
                                "rpgapi_backend_call_duration_seconds", "rpgapi_requests_in_flight", "rpgapi_pool_connections",
                                "rpgapi_reloads_total", "rpgapi_bundle_info", "rpgapi_ready", "rpgapi_tls_certificate_expiry_seconds",
                                "rpgapi_build_info", "rpgapi_start_time_seconds", "jvm_memory_used_bytes", "jvm_memory_max_bytes",
                                "process_open_fds", "process_max_fds", "jvm_gc_collection_seconds", "jvm_threads_current",
                                "jvm_threads_daemon", "process_cpu_seconds_total", "rpgapi_request_size_bytes",
                                "rpgapi_response_size_bytes", "rpgapi_last_reload_duration_seconds"})

    def test_the_dashboard_has_a_row_for_the_gateway_before_the_traffic(self):
        dashboard = self.dashboards()["gateway-metrics.json"]
        rows = [p for p in dashboard["panels"] if p["type"] == "row"]
        self.assertEqual([r["title"] for r in rows], ["The gateway", "The traffic"])
        gateway, traffic = rows[0]["gridPos"]["y"], rows[1]["gridPos"]["y"]
        self.assertLess(gateway, traffic)
        inside = [p["title"] for p in dashboard["panels"] if p["type"] != "row" and gateway < p["gridPos"]["y"] < traffic]
        for wanted in ("Version and revision", "Uptime", "Heap used against its limit", "Time in garbage collection", "Threads",
                       "Open file descriptors", "CPU"):
            self.assertTrue(any(t.startswith(wanted) for t in inside), f"no panel '{wanted}' in the row of the gateway")
        # No two panels overlap.
        boxes = [(p["gridPos"]["x"], p["gridPos"]["y"], p["gridPos"]["w"], p["gridPos"]["h"]) for p in dashboard["panels"]]
        for i, (x1, y1, w1, h1) in enumerate(boxes):
            for x2, y2, w2, h2 in boxes[i + 1:]:
                self.assertFalse(x1 < x2 + w2 and x2 < x1 + w1 and y1 < y2 + h2 and y2 < y1 + h1, f"panels overlap at {(x1, y1)}")
        ids = [p["id"] for p in dashboard["panels"]]
        self.assertEqual(len(ids), len(set(ids)))

    def test_a_percentile_is_taken_from_a_histogram_of_the_reference(self):
        text = (COMPANIONS / "grafana" / "dashboards" / "gateway-metrics.json").read_text(encoding="utf-8")
        for expr in re.findall(r'histogram_quantile\([0-9.]+, sum by \(le\) \(rate\((rpgapi_[a-z_]+)_bucket', text):
            self.assertIn(f"| `{expr}` | histogram |", METRICS_REFERENCE)

    def test_the_logs_dashboard_searches_by_the_fields_of_the_logs_reference(self):
        logs = (REPO / "docs" / "reference" / "logs" / "index.md").read_text(encoding="utf-8")
        dashboard = (COMPANIONS / "grafana" / "dashboards" / "gateway-logs.json").read_text(encoding="utf-8")
        for fieldname in set(re.findall(r"\|\s*(?:json\s*\|\s*)?(status|correlationId)\b", dashboard)):
            self.assertIn(f"`{fieldname}`", logs)
        for label in ("level",):
            self.assertIn(f"`{label}`", logs)

    def test_the_data_sources_of_the_dashboards_are_provisioned(self):
        provisioned = (COMPANIONS / "grafana" / "provisioning" / "datasources" / "datasources.yml").read_text(encoding="utf-8")
        uids = set(re.findall(r"uid: (\w+)", provisioned))
        for dashboard in self.dashboards().values():
            for panel in dashboard["panels"]:
                if panel["type"] != "row":
                    self.assertIn(panel["datasource"]["uid"], uids)


class TheSteps(unittest.TestCase):
    def test_the_regions_the_job_and_the_guides_use_exist(self):
        found = set(companions_steps.regions())
        for name in ("get-files", "version", "password", "bundle", "apis-start", "apis-call", "apis-stop", "metrics-start",
                     "metrics-calls", "metrics-query", "metrics-stop", "logs-start", "logs-call", "logs-query", "logs-stop", "both-start"):
            self.assertIn(name, found)

    def test_a_missing_region_is_an_error(self):
        self.assertEqual(companions_steps.main(["no-such-region"]), 2)

    def test_the_commands_use_only_the_local_address_and_the_published_ports(self):
        for name, lines in companions_steps.regions().items():
            for line in lines:
                for address in re.findall(r"https?://([^/\s'\"]+)", line):
                    self.assertTrue(address.startswith("127.0.0.1:") or address.startswith("github.com"), f"{name}: {address}")

    def test_the_example_is_not_named_steps_sh_so_the_docs_job_does_not_run_it(self):
        folder = REPO / "docs" / "examples" / "companions"
        self.assertTrue((folder / "commands.sh").is_file())
        self.assertFalse((folder / "steps.sh").exists())


class TheDigests(unittest.TestCase):
    def test_the_pins_are_read_from_the_compose_file(self):
        found = companions_digests.pins(COMPOSE)
        self.assertEqual({name for name, _, _ in found}, {"nginx", "swaggerapi/swagger-ui", "prom/prometheus", "grafana/alloy",
                                                          "grafana/loki", "grafana/grafana"})
        for _, tag, digest in found:
            self.assertRegex(digest, r"^[0-9a-f]{64}$")
            self.assertTrue(tag)

    def test_an_official_image_is_in_the_library_namespace(self):
        self.assertEqual(companions_digests.repository("nginx"), "library/nginx")
        self.assertEqual(companions_digests.repository("grafana/loki"), "grafana/loki")


if __name__ == "__main__":
    unittest.main()
