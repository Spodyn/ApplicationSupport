import json
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "infra/staging"))
import monitor  # noqa: E402

HEALTHY = "\n".join(f"{name}\tUp 3 hours (healthy)" for name in monitor.SERVICES) + "\nminio-init\tExited (0) 3 hours ago"


class MonitorTests(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = Path(folder.name)

    def test_missing_stopped_and_unhealthy_services_are_problems_but_a_finished_setup_is_not(self):
        self.assertEqual([], monitor.containers(HEALTHY))
        broken = HEALTHY.replace("api\tUp 3 hours (healthy)", "api\tUp 3 hours (unhealthy)").replace("web\tUp 3 hours", "web\tExited (1) 1 minute ago")
        self.assertEqual(["service api", "service web"], monitor.containers(broken))
        self.assertEqual(len(monitor.SERVICES), len(monitor.containers("")))

    def test_only_a_lasting_problem_raises_an_alarm(self):
        memory = self.folder / "seen.json"
        self.assertEqual([], monitor.lasting(["disk 91% full"], memory))
        self.assertEqual([], monitor.lasting(["disk 92% full", "service api"], memory))
        self.assertEqual(["disk 93% full"], monitor.lasting(["disk 93% full"], memory))
        self.assertEqual([], monitor.lasting([], memory))
        self.assertEqual([], monitor.lasting(["disk 93% full"], memory), "counted from the start again")

    def test_a_silent_company_is_reported_without_its_name_and_a_stopped_one_is_not(self):
        for slug, running in (("acme", True), ("other", True), ("stopped", False)):
            file = self.folder / "environments" / slug / "environment.json"
            file.parent.mkdir(parents=True)
            file.write_text(json.dumps({"running": running, "url": f"https://{slug}.example.test"}), encoding="utf-8")
        with mock.patch.object(monitor, "command", side_effect=lambda *a: HEALTHY if a[0] == "docker" else "active\n"), \
                mock.patch.object(monitor, "page_opens", side_effect=lambda url: "acme" not in url), \
                mock.patch.object(monitor, "certificate_days", return_value=5), \
                mock.patch.object(monitor.shutil, "disk_usage", return_value=mock.Mock(used=1, total=10)):
            self.assertEqual(["company environments not answering: 1 of 2", "certificate expires in 5 days"], monitor.check("example.test", self.folder))

    def test_the_watcher_hears_about_success_and_failure(self):
        with mock.patch.object(monitor.urllib.request, "urlopen") as sent:
            monitor.report("https://watcher.example.test/id", [])
            monitor.report("https://watcher.example.test/id", ["service api"])
        requests = [call.args[0] for call in sent.call_args_list]
        self.assertEqual(["https://watcher.example.test/id", "https://watcher.example.test/id/fail"], [request.full_url for request in requests])
        self.assertEqual([b"OK", b"service api"], [request.data for request in requests])


if __name__ == "__main__":
    unittest.main()
