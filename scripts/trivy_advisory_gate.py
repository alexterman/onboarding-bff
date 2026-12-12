#!/usr/bin/env python3
"""Block known published Maven advisories missing from Trivy's feed.

Input is Trivy's own package inventory:
  trivy fs --scanners vuln --format json --list-all-pkgs -o trivy-report.json .
  python3 scripts/trivy_advisory_gate.py trivy-report.json

This is a targeted advisory coverage overlay, not a new scanner or an
assurance that the remaining dependencies have no vulnerabilities.
"""
import json
import re
import sys
from pathlib import Path

# Maintainer-published advisories confirmed against the Maven coordinates.
# Tuples contain inclusive (first_affected, last_affected) version bounds.
ADVISORIES = (
    {
        "package": "com.aayushatharva.brotli4j:brotli4j",
        "affected": ((None, "1.23.0"),),
        "id": "CVE-2026-111497",
        "url": "https://github.com/hyperxpro/Brotli4j/security/advisories/GHSA-x524-jrqf-vwq6",
    },
    {
        "package": "com.fasterxml.jackson.core:jackson-databind",
        "affected": (("2.10.0", "2.18.11"), ("2.19.0", "2.21.7"), ("2.22.0", "2.22.3")),
        "id": "CVE-2026-110879",
        "url": "https://github.com/FasterXML/jackson-databind/security/advisories/GHSA-m8xf-2cr7-77ph",
    },
    {
        "package": "io.netty:netty-buffer",
        "affected": (("4.1.0", "4.1.139.Final"),),
        "id": "GHSA-rx4g-qxm6-238r",
        "url": "https://github.com/netty/netty/security/advisories/GHSA-rx4g-qxm6-238r",
    },
    {
        "package": "io.netty:netty-handler",
        "affected": (("4.1.0", "4.1.138.Final"),),
        "id": "GHSA-268p-9r42-7qp4",
        "url": "https://github.com/netty/netty/security/advisories/GHSA-268p-9r42-7qp4",
    },
)

def version_tuple(version):
    normalized = version.removesuffix(".Final")
    if not re.fullmatch(r"\d+(?:\.\d+)*", normalized):
        raise ValueError(f"Unknown Maven version {version!r}; fail closed")
    parts = tuple(int(p) for p in normalized.split("."))
    return parts + (0,) * max(0, 4 - len(parts))

def affected(version, ranges):
    actual = version_tuple(version)
    return any(
        (low is None or actual >= version_tuple(low))
        and (high is None or actual <= version_tuple(high))
        for low, high in ranges
    )

def scan_report(path):
    report = json.loads(path.read_text(encoding="utf-8"))
    results = report.get("Results") or []
    gradle = [r for r in results if r.get("Target", "").endswith("gradle.lockfile")]
    if not gradle:
        raise ValueError("Trivy did not inspect gradle.lockfile; refusing a false-green result")
    packages = {}
    for result in gradle:
        for pkg in result.get("Packages", []):
            packages.setdefault(pkg["Name"], set()).add(pkg["Version"])
    if not packages:
        raise ValueError("No Gradle packages reported; rerun Trivy with --list-all-pkgs")
    findings = []
    for advisory in ADVISORIES:
        for version in sorted(packages.get(advisory["package"], ())):
            if affected(version, advisory["affected"]):
                findings.append((advisory["id"], advisory["package"], version, advisory["url"]))
    return findings, len(packages)

def main():
    if len(sys.argv) != 2:
        print("Usage: python3 scripts/trivy_advisory_gate.py trivy-report.json", file=sys.stderr)
        return 2
    try:
        findings, count = scan_report(Path(sys.argv[1]))
    except (ValueError, KeyError, OSError, json.JSONDecodeError) as err:
        print(f"ERROR: {err}", file=sys.stderr)
        return 2
    print(f"Checked {count} Maven packages in Trivy's Gradle inventory")
    for vuln, package, version, url in findings:
        print(f"VULNERABLE: {package}:{version} — {vuln}\n  {url}")
    if findings:
        print(f"FAIL: {len(findings)} published advisory hit(s) missing from Trivy's Maven feed")
        return 1
    print("PASS: no hits from curated missing-advisory list (not a general clean bill)")
    return 0

if __name__ == "__main__":
    sys.exit(main())
