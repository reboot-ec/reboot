import tempfile
import unittest
from pathlib import Path
from backend import check_reports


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
