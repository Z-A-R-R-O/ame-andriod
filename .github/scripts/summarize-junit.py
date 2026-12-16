#!/usr/bin/env python3
"""Print JUnit XML totals without changing the test outcome."""
import glob
import sys
import xml.etree.ElementTree as ET
from typing import Dict, Iterable, List, Tuple


KEYS = ("tests", "failures", "errors", "skipped")


def _count_testcases(cases: Iterable[ET.Element]) -> Dict[str, int]:
    counts = {key: 0 for key in KEYS}
    for case in cases:
        counts["tests"] += 1
        if case.find("failure") is not None:
            counts["failures"] += 1
        if case.find("error") is not None:
            counts["errors"] += 1
        if case.find("skipped") is not None:
            counts["skipped"] += 1
    return counts


def _accumulate_suite_totals(element: ET.Element, totals: Dict[str, int]) -> None:
    if element.tag == "testsuites":
        child_suites = element.findall("testsuite")
        if child_suites:
            for suite in child_suites:
                _accumulate_suite_totals(suite, totals)
            return
        if element.get("tests") is not None:
            for key in KEYS:
                totals[key] += int(element.get(key, 0))
            return
        case_counts = _count_testcases(element.findall("testcase"))
        for key in KEYS:
            totals[key] += case_counts[key]
        return

    if element.tag == "testsuite":
        # Stop descending when a suite already carries rolled-up attributes to prevent double counting.
        if element.get("tests") is not None:
            for key in KEYS:
                totals[key] += int(element.get(key, 0))
            return
        child_suites = element.findall("testsuite")
        if child_suites:
            for suite in child_suites:
                _accumulate_suite_totals(suite, totals)
            case_counts = _count_testcases(element.findall("testcase"))
            for key in KEYS:
                totals[key] += case_counts[key]
            return
        case_counts = _count_testcases(element.findall("testcase"))
        for key in KEYS:
            totals[key] += case_counts[key]


def summarize_xml_roots(roots: Iterable[ET.Element]) -> Tuple[Dict[str, int], List[str]]:
    """Compute aggregate JUnit totals and CI error annotations across parsed XML roots."""
    totals = {key: 0 for key in KEYS}
    error_lines: List[str] = []
    for root in roots:
        if root.tag not in ("testsuite", "testsuites"):
            continue
        _accumulate_suite_totals(root, totals)
        for case in root.findall(".//testcase"):
            for failure in list(case.findall("failure")) + list(case.findall("error")):
                message = (failure.get("message") or failure.text or "test failed").replace("\n", " ")[:500]
                error_lines.append(
                    f"::error title={case.get('classname', '')}.{case.get('name', '')}::{message}"
                )
    return totals, error_lines


def summarize_paths(pattern: str) -> Tuple[Dict[str, int], List[str]]:
    """Parse JUnit XML files matching glob pattern and return totals and error lines."""
    paths = sorted(glob.glob(pattern, recursive=True))
    roots = [ET.parse(path).getroot() for path in paths]
    return summarize_xml_roots(roots)


def main(argv: List[str]) -> int:
    if len(argv) < 3:
        raise SystemExit("Usage: summarize-junit.py <xml-glob> <summary-output-path>")
    totals, error_lines = summarize_paths(argv[1])
    for err in error_lines:
        print(err)
    line = "JUnit results: " + ", ".join(f"{key}={value}" for key, value in totals.items())
    print(line)
    print(f"::notice title=JUnit totals::{line}")
    with open(argv[2], "a", encoding="utf-8") as summary:
        summary.write(line + "\n")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
