import tempfile
import unittest
from pathlib import Path
from backend import check_reports, check_test_reports


class Evidence(unittest.TestCase):
    def test_require_integration_and_coverage(self):
        with tempfile.TemporaryDirectory() as folder:
            target = Path(folder) / "target"
            unit = target / "surefire-reports/TEST-Unit.xml"
            integration = target / "failsafe-reports/TEST-ExampleIT.xml"
            coverage = target / "site/jacoco/jacoco.xml"
            for path in (unit, integration, coverage):
                path.parent.mkdir(parents=True)
            suite = '<testsuite name="test.{}" tests="1" errors="0" failures="0" skipped="{}"/>'
            unit.write_text(suite.format("UnitTest", 0))
            coverage.write_text('<report><counter type="INSTRUCTION" covered="4"/></report>')
            required = ["ExampleIT"]
            with self.assertRaises(ValueError):
                check_reports(target, required)
            integration.write_text(suite.format("ExampleIT", 1))
            with self.assertRaises(ValueError):
                check_reports(target, required)
            integration.write_text(suite.format("ExampleIT", 0))
            coverage.write_text('<report/>')
            with self.assertRaises(ValueError):
                check_reports(target, required)
            coverage.write_text('<report><counter type="INSTRUCTION" covered="4"/></report>')
            check_reports(target, required)

    def test_missing_and_invalid_report_files_raise_value_error(self):
        with tempfile.TemporaryDirectory() as folder:
            target = Path(folder) / "target"
            with self.assertRaisesRegex(ValueError, "Missing Maven test reports"):
                check_test_reports(target)

            report = target / "surefire-reports/TEST-UnitTest.xml"
            report.parent.mkdir(parents=True)
            report.write_text("<testsuite")
            with self.assertRaisesRegex(ValueError, "Maven test report"):
                check_test_reports(target)

    def test_missing_and_invalid_coverage_raise_value_error(self):
        with tempfile.TemporaryDirectory() as folder:
            target = Path(folder) / "target"
            report = target / "surefire-reports/TEST-UnitTest.xml"
            report.parent.mkdir(parents=True)
            report.write_text(
                '<testsuite name="test.UnitTest" tests="1" errors="0" '
                'failures="0" skipped="0"/>'
            )
            with self.assertRaisesRegex(ValueError, "JaCoCo coverage report"):
                check_reports(target, [])

            coverage = target / "site/jacoco/jacoco.xml"
            coverage.parent.mkdir(parents=True)
            coverage.write_text("<report")
            with self.assertRaisesRegex(ValueError, "JaCoCo coverage report"):
                check_reports(target, [])
