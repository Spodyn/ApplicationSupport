"""DEC-DAILY-LOGS-001 / DEC-LOG-VIEWS-001: one text file per UTC day for all companies, no lost line, 100 days, bounded size."""
from datetime import date, datetime, timezone
import gzip
import json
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
        daily_logs.collect(self.directory, datetime(*moment, tzinfo=timezone.utc), "test")

    def read(self, name):
        return (self.directory / name).read_text(encoding="utf-8")

    def test_lines_are_split_by_utc_day_and_ordered_across_services(self):
        self.logs = {"a": "2026-12-30T23:59:59.900000000Z late\n2026-12-31T00:00:00.100000000Z \x1b[31mred\x1b[0m\n",
                     "w": "2026-12-30T23:59:59.500Z web first\n"}
        self.run_at(2026, 12, 31, 0, 1, 0)
        self.assertEqual("2026-12-30 23:59:59.500 UTC  test         web       -     -  web first\n"
                         "2026-12-30 23:59:59.900 UTC  test         api       -     -  late\n",
                         self.read("2026-12-30.txt"))
        self.assertEqual("2026-12-31 00:00:00.100 UTC  test         api       -     -  red\n", self.read("2026-12-31.txt"))

    def test_nothing_is_repeated_or_skipped_between_runs(self):
        self.logs = {"a": "".join(f"2026-12-31T10:00:{second:02d}.5Z line {second}\n" for second in range(60))}
        for second in (10, 11, 40):
            self.run_at(2026, 12, 31, 10, 0, second)
        self.run_at(2026, 12, 31, 10, 2, 0)
        lines = [line.rsplit("line ", 1)[1] for line in self.read("2026-12-31.txt").splitlines()]
        self.assertEqual([str(second) for second in range(60)], lines)

    def test_all_companies_share_one_file_and_other_projects_are_ignored(self):
        self.logs = {"a": "2026-12-31T10:00:01Z ours\n", "c": "2026-12-31T10:00:00Z hello\n", "x": "2026-12-31T10:00:00Z foreign\n"}
        self.run_at(2026, 12, 31, 10, 1, 0)
        self.assertEqual(["2026-12-31 10:00:00.000 UTC  acme         api-blue  -     -  hello",
                          "2026-12-31 10:00:01.000 UTC  test         api       -     -  ours"], self.read("2026-12-31.txt").splitlines())
        self.assertFalse((self.directory / "acme").exists())

    def test_structured_lines_become_readable_and_keep_the_person_and_the_stack_trace(self):
        api = {"message": "POST /api/v1/cases/{caseId}/claim -> 500 in 12 ms", "logger_name": "com.example.request", "level": "ERROR",
               "user": "anna@example.test", "correlationId": "abc-1", "stack_trace": "java.lang.X: y\n\tat a.b(C.java:1)\n"}
        caddy = {"level": "error", "logger": "http.log.error", "msg": "refused", "status": 502,
                 "request": {"method": "GET", "host": "h.test", "uri": "/reset?token=hidden", "headers": {"Cookie": ["hidden"]}}}
        self.logs = {"a": f"2026-12-31T10:00:00Z {json.dumps(api)}\n", "w": f"2026-12-31T10:00:01Z {json.dumps(caddy)}\n"}
        self.run_at(2026, 12, 31, 10, 1, 0)
        written = self.read("2026-12-31.txt")
        self.assertIn("api       ERROR anna@example.test  request: POST /api/v1/cases/{caseId}/claim -> 500 in 12 ms  [abc-1]", written)
        self.assertIn("\n    java.lang.X: y\n    \tat a.b(C.java:1)\n", written)
        self.assertIn("ERROR -  error: refused  GET h.test/reset  status=502", written)
        self.assertNotIn("hidden", written)

    def test_routine_lines_and_database_values_are_left_out_and_repetition_is_counted(self):
        self.logs = {"a": "2026-12-31T10:00:00Z Failed to publish metrics to OTLP receiver (x)\n2026-12-31T10:00:01Z \n"
                          + "".join(f"2026-12-31T10:00:0{second}Z again\n" for second in (2, 3, 4)),
                     "w": "2026-12-31T10:00:05Z 2026-12-31 10:00:05.1 UTC [7] ERROR:  duplicate key\n"
                          "2026-12-31T10:00:06Z 2026-12-31 10:00:05.1 UTC [7] DETAIL:  Key (email)=(anna@example.test)\n"}
        self.run_at(2026, 12, 31, 10, 1, 0)
        lines = self.read("2026-12-31.txt").splitlines()
        self.assertEqual(2, len(lines))
        self.assertTrue(lines[0].endswith("again  (x3)"))
        self.assertTrue(lines[1].endswith("ERROR -  duplicate key"))

    def test_files_older_than_a_week_are_compressed_and_late_lines_are_added(self):
        self.directory.mkdir(parents=True)
        for name in ("2026-12-23.txt", "2026-12-24.txt"):
            (self.directory / name).write_text("first\n", encoding="utf-8")
        daily_logs.compress(self.directory, date(2026, 12, 31))
        self.assertEqual(["2026-12-23.txt.gz", "2026-12-24.txt"], sorted(path.name for path in self.directory.iterdir()))
        (self.directory / "2026-12-23.txt").write_text("late\n", encoding="utf-8")
        daily_logs.compress(self.directory, date(2026, 12, 31))
        with gzip.open(self.directory / "2026-12-23.txt.gz", "rt", encoding="utf-8") as packed:
            self.assertEqual("first\nlate\n", packed.read())

    def test_the_oldest_files_go_first_when_the_size_limit_is_reached(self):
        self.directory.mkdir(parents=True)
        for name in ("2026-12-01.txt.gz", "2026-12-30.txt", "2026-12-31.txt"):
            (self.directory / name).write_bytes(b"x" * 100)
        daily_logs.expire(self.directory, date(2026, 12, 31), limit=250)
        self.assertEqual(["2026-12-30.txt", "2026-12-31.txt"], sorted(path.name for path in self.directory.iterdir()))
        daily_logs.expire(self.directory, date(2026, 12, 31), limit=10)
        self.assertEqual(["2026-12-31.txt"], [path.name for path in self.directory.iterdir()])

    def test_files_disappear_after_a_hundred_days_and_nothing_else_does(self):
        (self.directory / "acme").mkdir(parents=True)
        for name in ("2026-09-21.txt", "2026-09-22.txt", "2026-09-20.txt.gz", "acme/2026-01-01.txt", "notes.txt"):
            (self.directory / name).write_text("x", encoding="utf-8")
        daily_logs.expire(self.directory, date(2026, 12, 31))
        left = sorted(path.name for path in self.directory.rglob("*.txt"))
        self.assertEqual(["2026-09-22.txt", "notes.txt"], left)


if __name__ == "__main__":
    unittest.main()
