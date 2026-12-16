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
line = "JUnit results: " + ", ".join(f"{key}={value}" for key, value in totals.items())
print(line)
with open(sys.argv[2], "a", encoding="utf-8") as summary:
    summary.write(line + "\n")
