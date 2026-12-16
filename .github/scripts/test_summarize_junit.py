#!/usr/bin/env python3
"""Regression tests for summarize-junit.py across testsuite and testsuites XML formats."""
import importlib.util
import tempfile
import unittest
from pathlib import Path

SCRIPT_PATH = Path(__file__).with_name("summarize-junit.py")
SPEC = importlib.util.spec_from_file_location("summarize_junit", SCRIPT_PATH)
assert SPEC is not None and SPEC.loader is not None
summarize_junit = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(summarize_junit)


class SummarizeJunitTest(unittest.TestCase):
    def test_single_testsuite_root(self) -> None:
        xml = """<?xml version="1.0" encoding="UTF-8"?>
        <testsuite name="SampleTest" tests="4" failures="1" errors="1" skipped="1">
          <testcase classname="SampleTest" name="passes"/>
          <testcase classname="SampleTest" name="fails"><failure message="bad value"/></testcase>
          <testcase classname="SampleTest" name="errs"><error message="boom"/></testcase>
          <testcase classname="SampleTest" name="skips"><skipped/></testcase>
        </testsuite>"""
        with tempfile.TemporaryDirectory() as tmp:
            xml_path = Path(tmp) / "TEST-sample.xml"
            xml_path.write_text(xml, encoding="utf-8")
            totals, errors = summarize_junit.summarize_paths(str(Path(tmp) / "*.xml"))
        self.assertEqual(totals, {"tests": 4, "failures": 1, "errors": 1, "skipped": 1})
        self.assertEqual(len(errors), 2)
        self.assertIn("::error title=SampleTest.fails::bad value", errors[0])
        self.assertIn("::error title=SampleTest.errs::boom", errors[1])

    def test_testsuites_root_does_not_double_count(self) -> None:
        xml = """<?xml version="1.0" encoding="UTF-8"?>
        <testsuites tests="14" failures="2" errors="1" skipped="1">
          <testsuite name="SuiteA" tests="5" failures="1" errors="0" skipped="0">
            <testcase classname="SuiteA" name="t1"><failure>trace text</failure></testcase>
          </testsuite>
          <testsuite name="SuiteB" tests="9" failures="1" errors="1" skipped="1">
            <testcase classname="SuiteB" name="t2"><failure message="f2"/></testcase>
            <testcase classname="SuiteB" name="t3"><error message="e3"/></testcase>
            <testcase classname="SuiteB" name="t4"><skipped/></testcase>
          </testsuite>
        </testsuites>"""
        with tempfile.TemporaryDirectory() as tmp:
            xml_path = Path(tmp) / "TEST-connected.xml"
            xml_path.write_text(xml, encoding="utf-8")
            totals, errors = summarize_junit.summarize_paths(str(Path(tmp) / "*.xml"))
        self.assertEqual(totals, {"tests": 14, "failures": 2, "errors": 1, "skipped": 1})
        self.assertEqual(len(errors), 3)

    def test_nested_testsuite_with_rolled_up_parent_does_not_double_count(self) -> None:
        xml = """<?xml version="1.0" encoding="UTF-8"?>
        <testsuites>
          <testsuite name="Outer" tests="3" failures="1" errors="0" skipped="1">
            <testsuite name="Inner" tests="2" failures="1" errors="0" skipped="0">
              <testcase classname="Inner" name="innerFail"><failure message="inner"/></testcase>
            </testsuite>
            <testcase classname="Outer" name="outerSkip"><skipped/></testcase>
          </testsuite>
        </testsuites>"""
        with tempfile.TemporaryDirectory() as tmp:
            xml_path = Path(tmp) / "TEST-nested.xml"
            xml_path.write_text(xml, encoding="utf-8")
            totals, errors = summarize_junit.summarize_paths(str(Path(tmp) / "*.xml"))
        self.assertEqual(totals, {"tests": 3, "failures": 1, "errors": 0, "skipped": 1})
        self.assertEqual(len(errors), 1)
        self.assertIn("Inner.innerFail", errors[0])

    def test_nested_testsuite_without_parent_totals_aggregates_children(self) -> None:
        xml = """<?xml version="1.0" encoding="UTF-8"?>
        <testsuite name="Container">
          <testsuite name="ChildA" tests="2" failures="0" errors="1" skipped="0">
            <testcase classname="ChildA" name="errCase"><error message="crash"/></testcase>
          </testsuite>
          <testsuite name="ChildB" tests="3" failures="1" errors="0" skipped="2">
            <testcase classname="ChildB" name="failCase"><failure message="wrong"/></testcase>
          </testsuite>
        </testsuite>"""
        with tempfile.TemporaryDirectory() as tmp:
            xml_path = Path(tmp) / "TEST-container.xml"
            xml_path.write_text(xml, encoding="utf-8")
            totals, errors = summarize_junit.summarize_paths(str(Path(tmp) / "*.xml"))
        self.assertEqual(totals, {"tests": 5, "failures": 1, "errors": 1, "skipped": 2})
        self.assertEqual(len(errors), 2)

    def test_cli_appends_summary_file(self) -> None:
        xml = '<testsuites tests="2" failures="0" errors="0" skipped="1"/>'
        with tempfile.TemporaryDirectory() as tmp:
            xml_path = Path(tmp) / "TEST-empty-suites.xml"
            summary_path = Path(tmp) / "summary.txt"
            xml_path.write_text(xml, encoding="utf-8")
            rc = summarize_junit.main(["summarize-junit.py", str(xml_path), str(summary_path)])
            self.assertEqual(rc, 0)
            self.assertEqual(
                summary_path.read_text(encoding="utf-8").strip(),
                "JUnit results: tests=2, failures=0, errors=0, skipped=1",
            )


if __name__ == "__main__":
    unittest.main()
