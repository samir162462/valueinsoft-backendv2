"""Fail CI when a required suite is absent, empty, skipped, or unsuccessful."""
import argparse
import json
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET


def verify(reports, required):
    cases = {name: [] for name in required}
    errors = []
    for report in Path(reports).glob("TEST-*.xml"):
        try:
            root = ET.parse(report).getroot()
            for case in root.iter("testcase"):
                name = case.get("classname", root.get("name", ""))
                if name in cases:
                    cases[name].append(case)
        except (ET.ParseError, OSError) as exc:
            errors.append(f"Unreadable report {report}: {exc}")
    for name, tests in cases.items():
        if not tests:
            errors.append(f"Required suite missing or empty: {name}")
        for case in tests:
            for state in ("failure", "error", "skipped"):
                if case.find(state) is not None:
                    errors.append(f"Required test {state}: {name}.{case.get('name')}")
    return errors


def inventory_errors(source, manifest):
    discovered = {group: set() for group in manifest}
    for path in Path(source).rglob("*.java"):
        text = path.read_text(encoding="utf-8-sig")
        if re.search(r"\babstract\s+class\s+", text):
            continue
        package = re.search(r"^package\s+([\w.]+);", text, re.M)
        if not package:
            continue
        name = package[1] + "." + path.stem
        for group in manifest:
            if re.search(r'@(?:org\.junit\.jupiter\.api\.)?Tag\("' + re.escape(group) + r'"\)', text):
                discovered[group].add(name)
        if re.search(r"extends\s+AbstractPostgresIntegrationTest\b", text):
            discovered["postgres"].add(name)
    errors = []
    for group, expected in manifest.items():
        if set(expected) != discovered[group]:
            errors.append(f"{group} inventory mismatch: {sorted(set(expected) ^ discovered[group])}")
    return errors


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--group", required=True, choices=("postgres", "external-services"))
    parser.add_argument("--suite", help="One matrix job's fully-qualified class name")
    parser.add_argument("--reports", default="target/surefire-reports")
    parser.add_argument("--source", default="src/test/java")
    parser.add_argument("--manifest", default="scripts/required-test-suites.json")
    parser.add_argument("--workflow", default=".github/workflows/ci.yml")
    parser.add_argument("--inventory-only", action="store_true")
    args = parser.parse_args()
    manifest = json.loads(Path(args.manifest).read_text(encoding="utf-8-sig"))
    errors = inventory_errors(args.source, manifest)
    workflow = Path(args.workflow).read_text(encoding="utf-8-sig")
    matrix_suites = set(re.findall(r"^\s+- (com\.[\w.]+(?:Test|IT))\s*$", workflow, re.M))
    if matrix_suites != set(manifest["external-services"]):
        errors.append("External-service CI matrix differs from required suite inventory")
    required = manifest[args.group]
    if args.suite:
        if args.suite not in required:
            errors.append(f"Suite is not required in group {args.group}: {args.suite}")
        required = [args.suite]
    if not args.inventory_only:
        errors.extend(verify(args.reports, required))
    for error in errors:
        print(error, file=sys.stderr)
    if errors:
        return 1
    print(f"Verified {len(required)} required suites ({args.group})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
