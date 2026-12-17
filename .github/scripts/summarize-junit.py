#!/usr/bin/env python3
"""Print JUnit XML totals without changing the test outcome."""
import glob
import sys
import xml.etree.ElementTree as ET

paths = glob.glob(sys.argv[1], recursive=True)
totals = dict(tests=0, failures=0, errors=0, skipped=0)
for path in paths:
    root = ET.parse(path).getroot()
    if root.tag != "testsuite":
        continue
    for key in totals:
        totals[key] += int(root.get(key, 0))
    for case in root.findall("testcase"):
        for failure in list(case.findall("failure")) + list(case.findall("error")):
            message = (failure.get("message") or failure.text or "test failed").replace("\n", " ")[:500]
            print(f"::error title={case.get('classname', '')}.{case.get('name', '')}::{message}")
line = "JUnit results: " + ", ".join(f"{key}={value}" for key, value in totals.items())
print(line)
print(f"::notice title=JUnit totals::{line}")
with open(sys.argv[2], "a", encoding="utf-8") as summary:
    summary.write(line + "\n")
