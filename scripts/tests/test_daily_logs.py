"""DEC-DAILY-LOGS-001: one text file per UTC day, no lost or repeated line, 100 days."""
from datetime import date, datetime, timezone
from pathlib import Path
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "infra/staging"))
import daily_logs  # noqa: E402


class DailyLogsTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.directory = Path(folder.name) / "logs"
        self.logs = {}
        patch = mock.patch.object(daily_logs, "docker", side_effect=self.docker)
        patch.start()
        self.addCleanup(patch.stop)

    def docker(self, *arguments):
        if arguments[0] == "ps":
            return "a\tusi-staging\tapi\nw\tusi-staging\tweb\nc\tusi-env-acme\tapi-blue\nx\tother\tdb\n"
        # Like Docker, --since and --until are only approximate limits here; the program has to cut exactly.
        return self.logs.get(arguments[-1], "")

    def run_at(self, *moment):
        daily_logs.collect(self.directory, datetime(*moment, tzinfo=timezone.utc))

    def read(self, name):
        return (self.directory / name).read_text(encoding="utf-8")

    def test_lines_are_split_by_utc_day_and_ordered_across_services(self):
        self.logs = {"a": "2026-12-30T23:59:59.900000000Z late\n2026-12-31T00:00:00.100000000Z \x1b[31mred\x1b[0m\n",
                     "w": "2026-12-30T23:59:59.500Z web first\n"}
        self.run_at(2026, 12, 31, 0, 1, 0)
        self.assertEqual("2026-12-30 23:59:59.500 UTC  web       web first\n2026-12-30 23:59:59.900 UTC  api       late\n",
                         self.read("2026-12-30.txt"))
        self.assertEqual("2026-12-31 00:00:00.100 UTC  api       red\n", self.read("2026-12-31.txt"))

    def test_nothing_is_repeated_or_skipped_between_runs(self):
        self.logs = {"a": "".join(f"2026-12-31T10:00:{second:02d}.5Z line {second}\n" for second in range(60))}
        for second in (10, 11, 40):
            self.run_at(2026, 12, 31, 10, 0, second)
        self.run_at(2026, 12, 31, 10, 2, 0)
        lines = [line.rsplit("line ", 1)[1] for line in self.read("2026-12-31.txt").splitlines()]
        self.assertEqual([str(second) for second in range(60)], lines)

    def test_a_company_has_its_own_folder_and_other_projects_are_ignored(self):
        self.logs = {"c": "2026-12-31T10:00:00Z hello\n", "x": "2026-12-31T10:00:00Z foreign\n"}
        self.run_at(2026, 12, 31, 10, 1, 0)
        self.assertIn("hello", self.read("acme/2026-12-31.txt"))
        self.assertFalse((self.directory / "2026-12-31.txt").exists())

    def test_files_disappear_after_a_hundred_days_and_nothing_else_does(self):
        (self.directory / "acme").mkdir(parents=True)
        for name in ("2026-09-21.txt", "2026-09-22.txt", "acme/2026-01-01.txt", "notes.txt"):
            (self.directory / name).write_text("x", encoding="utf-8")
        daily_logs.expire(self.directory, date(2026, 12, 31))
        left = sorted(path.name for path in self.directory.rglob("*.txt"))
        self.assertEqual(["2026-09-22.txt", "notes.txt"], left)


if __name__ == "__main__":
    unittest.main()
