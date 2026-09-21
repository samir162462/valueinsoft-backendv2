import tempfile
import unittest
from pathlib import Path
from verify_test_reports import verify, inventory_errors


class ReportGateTest(unittest.TestCase):
    def check(self, content):
        with tempfile.TemporaryDirectory() as directory:
            if content is not None:
                Path(directory, "TEST-example.xml").write_text(content, encoding="utf-8")
            return verify(directory, ["example.RequiredTest"])

    def test_successful_cases_are_accepted(self):
        self.assertEqual([], self.check('<testsuite><testcase classname="example.RequiredTest" name="works"/></testsuite>'))

    def test_missing_or_zero_cases_are_rejected(self):
        for content in (None, '<testsuite tests="0"/>', '<testsuite><testcase classname="Other"/></testsuite>'):
            with self.subTest(content=content):
                self.assertTrue(self.check(content))

    def test_failed_errored_and_skipped_cases_are_rejected(self):
        for state in ("failure", "error", "skipped"):
            with self.subTest(state=state):
                self.assertTrue(self.check(f'<testsuite><testcase classname="example.RequiredTest"><{state}/></testcase></testsuite>'))

    def test_malformed_report_is_rejected(self):
        self.assertTrue(self.check('<testsuite'))

    def test_unlisted_container_suite_is_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            Path(directory, "NewTest.java").write_text('package example;\n@Tag("postgres") class NewTest {}', encoding="utf-8")
            self.assertTrue(inventory_errors(directory, {"postgres": []}))
            self.assertEqual([], inventory_errors(directory, {"postgres": ["example.NewTest"]}))


if __name__ == "__main__":
    unittest.main()
