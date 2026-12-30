"""DEC-PLATFORM-001: the server agent without Docker; the real installation is covered by infra/platform/acceptance.py."""
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest import mock

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "infra/platform"))
import agent  # noqa: E402
import build_release  # noqa: E402
import migrations  # noqa: E402

RELEASES = [{"version": "2", "api": "api:2", "web": "web:2"}, {"version": "1", "api": "api:1", "web": "web:1"}]

ENTRY = "one-time-value"


class Fake(agent.Environment):
    """Records what would be done and can fail at a chosen moment."""

    def __init__(self, state, broken=None):
        super().__init__(state, "acme", agent.DEFAULTS)
        self.done, self.broken = [], broken
        self.save({"active": "blue", "release": "1", "previousRelease": None, "running": True, "port": 8201, "url": "http://acme.localhost:8201"})

    def compose(self, *arguments, code="SERVICES_FAILED", check=True, **_):
        self.done.append(" ".join(arguments))
        if self.broken == "start" and "up" in arguments:
            raise agent.Failed(code)
        return 0

    def backup(self, step):
        self.done.append("backup")
        if self.broken == "backup":
            raise agent.Failed("BACKUP_FAILED")

    def request(self, colour, path, body=None, code=""):
        if body is not None:
            self.done.append(f"{path} {body}")
        if path.endswith("/entry"):
            return {"token": ENTRY, "expiresAt": "2026-12-30T12:00:00Z"}
        return {"activeUsers": 1, "connectedProviders": 0, "aiLimitCents": 300, "aiCostMicroUsd": 1500, "providedMail": "off"}

    def watch(self, seconds):
        return self.broken != "watch"

    def routed(self):
        text = (self.root / "proxy/Caddyfile").read_text(encoding="utf-8")
        return "green" if "api-green:8080" in text else "blue"


class AgentTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.state = Path(folder.name)
        patch = mock.patch.object(agent, "run", return_value=0)
        patch.start()
        self.addCleanup(patch.stop)

    def replace(self, broken=None, target="2"):
        environment = Fake(self.state, broken)
        try:
            environment.replace({"payload": {"release": target}}, RELEASES, lambda step: environment.done.append("#" + step))
            code = None
        except agent.Failed as failure:
            code = failure.code
        return environment, code

    def test_update_backs_up_checks_and_only_then_switches_and_stops_the_old_version(self):
        environment, code = self.replace()
        self.assertIsNone(code)
        order = [environment.done.index(entry) for entry in ("backup", "#CHECKING_VERSION", "#SWITCHING", "stop api-blue")]
        self.assertEqual(order, sorted(order))
        self.assertNotIn("stop api-blue web-blue", environment.done)  # its files serve pages opened before the update
        data = environment.load()
        self.assertEqual(("green", "2", "1"), (data["active"], data["release"], data["previousRelease"]))
        self.assertEqual("green", environment.routed())

    def test_failures_leave_the_running_version_in_service(self):
        for broken, expected in (("backup", "BACKUP_FAILED"), ("start", "VERSION_UNHEALTHY"), ("watch", "VERSION_UNHEALTHY")):
            with self.subTest(broken):
                environment, code = self.replace(broken)
                self.assertEqual(expected, code)
                self.assertEqual(("blue", "1"), (environment.load()["active"], environment.load()["release"]))
                self.assertFalse([entry for entry in environment.done if entry.startswith("stop") and "blue" in entry])
                if broken == "watch":
                    self.assertEqual("blue", environment.routed())

    def test_unknown_version_changes_nothing(self):
        environment, code = self.replace(target="3")
        self.assertEqual("VERSION_MISSING", code)
        self.assertEqual(["#PREPARING"], environment.done)

    def test_update_interrupted_after_the_switch_is_only_cleaned_up(self):
        environment, _ = self.replace()
        environment.done.clear()
        environment.replace({"payload": {"release": "2"}}, RELEASES, lambda step: None)
        self.assertEqual(["stop api-blue"], environment.done)

    def test_a_company_is_deleted_whole_but_never_while_it_runs(self):
        environment = Fake(self.state)
        backup = environment.root / "backups/20261230T000000Z"
        backup.mkdir(parents=True)
        (environment.root / "variables.env").write_text("X=1", encoding="utf-8")
        agent.run.return_value = ""
        with self.assertRaises(agent.Failed) as caught:
            environment.delete(lambda step: None)
        self.assertEqual("ENVIRONMENT_RUNNING", caught.exception.code)
        self.assertEqual([], environment.done)

        environment.stop(lambda step: None)
        environment.stop(lambda step: None)  # a repeated order is not an error
        agent.run.return_value = "usi-env-acme_postgres_data"
        with self.assertRaises(agent.Failed):
            environment.delete(lambda step: None)
        self.assertTrue(backup.exists(), "files stay while Docker still holds data, so the order can be repeated")
        agent.run.return_value = ""
        environment.delete(lambda step: None)
        self.assertIn("down --volumes --remove-orphans", environment.done)
        self.assertFalse(environment.root.exists())
        environment.delete(lambda step: None)

    def test_the_ai_limit_is_passed_on_only_when_it_differs(self):
        environment = Fake(self.state)
        environment.apply_ai_limit(500)
        with mock.patch.object(environment, "serving", return_value=True):
            self.assertEqual(1500, environment.observe()["aiCostMicroUsd"])
        for same in (300, None):
            environment.apply_ai_limit(same)
        self.assertEqual([], environment.done, "nothing before the first answer, nor when nothing changed")
        environment.apply_ai_limit(0)
        self.assertEqual(["/api/v1/provisioning/ai-limit {'limitCents': 0}"], environment.done)

    def test_the_owners_mail_server_is_handed_over_only_when_it_differs_and_is_never_logged(self):
        environment = Fake(self.state)
        server = {"version": "v2", "enabled": True, "host": "smtp.example.test"}
        environment.apply_mail(server)
        with mock.patch.object(environment, "serving", return_value=True):
            self.assertEqual("off", environment.observe()["providedMail"])
        for same in (None, {"version": "off", "enabled": False}):
            environment.apply_mail(same)
        self.assertEqual([], environment.done)
        with self.assertLogs("usi-agent") as log:
            environment.apply_mail(server)
        self.assertEqual([f"/api/v1/provisioning/mail {server}"], environment.done)
        self.assertNotIn("smtp.example.test", " ".join(log.output))

    def test_the_superadmin_gets_a_one_time_token_of_a_running_company(self):
        environment = Fake(self.state)
        steps = []
        found = environment.enter({"payload": {"personId": "p", "name": "Owner"}}, steps.append)
        self.assertEqual(ENTRY, found["activationToken"])
        self.assertEqual(["OPENING"], steps)

    def test_the_owners_gemini_key_reaches_a_company_only_when_configured(self):
        images = {colour: {"api": "a", "web": "w"} for colour in agent.COLOURS}
        environment = Fake(self.state)
        (environment.root / "core").mkdir()
        environment.write_variables(environment.load(), images)
        self.assertFalse((environment.root / "core/usi.ai.gemini-api-key").exists())
        source = self.state / "key"
        source.write_text("test-only-value\n", encoding="utf-8")
        environment.settings = {**agent.DEFAULTS, "geminiKeyFile": str(source), "geminiRelay": True}
        environment.write_variables(environment.load(), images)
        self.assertEqual("test-only-value", (environment.root / "core/usi.ai.gemini-api-key").read_text(encoding="utf-8"))
        variables = (environment.root / "variables.env").read_text(encoding="utf-8")
        self.assertIn("USI_GEMINI_HOST=generativelanguage.googleapis.com", variables)
        self.assertNotIn("test-only-value", variables)

    def test_service_endpoints_are_closed_at_the_entrance(self):
        text = agent.proxy_config("blue", None)
        private = next(line for line in text.splitlines() if "@private path" in line)
        for path in ("/actuator/*", "/api/v1/provisioning/*", "/api/v1/platform/*", "/api/v1/platform-agent/*"):
            self.assertIn(path, private)
        # Caddy runs `handle` before `respond`, so only the first `handle` really closes them.
        self.assertLess(text.index("handle @private"), text.index("handle @backend"))
        self.assertNotIn("web-green", text)
        self.assertIn("web-blue", agent.proxy_config("green", "blue"))

    def test_visitor_address_is_believed_only_behind_the_public_entrance(self):
        self.assertNotIn("trusted_proxies", agent.proxy_config("blue", None))
        self.assertIn("trusted_proxies static private_ranges", agent.proxy_config("blue", None, True))

    def variables(self, url, **settings):
        environment = agent.Environment(self.state, "acme", {**agent.DEFAULTS, **settings})
        images = {colour: {"api": "api:1", "web": "web:1"} for colour in agent.COLOURS}
        environment.write_variables({"url": url, "port": 8202}, images)
        return dict(line.split("=", 1) for line in (environment.root / "variables.env").read_text(encoding="utf-8").splitlines())

    def test_https_address_secures_the_session_and_joins_the_public_entrance(self):
        local = self.variables("http://acme.localhost:8202")
        self.assertEqual("false", local["USI_PUBLIC_HTTPS"])
        self.assertNotIn("USI_ENTRANCE_NETWORK", local)
        public = self.variables("https://acme.example.test", entranceNetwork="hdinbox-companies")
        self.assertEqual(("true", "hdinbox-companies", "true"),
                         (public["USI_PUBLIC_HTTPS"], public["USI_ENTRANCE_NETWORK"], public["USI_ENTRANCE_SHARED"]))
        self.assertEqual("https://acme.example.test", public["USI_CALLBACK_URL"])

    def test_values_cannot_leave_the_curl_configuration(self):
        text = agent.curl_config("t" * 64, "/x", {"email": 'a"\nurl = "http://evil'})
        self.assertEqual(1, sum(line.startswith("url") for line in text.splitlines()))

    def test_work_with_unexpected_values_is_refused(self):
        good = {"slug": "acme", "publicUrl": "http://acme.localhost:8201", "port": 8201, "kind": "NOPE", "payload": {}}
        for change in ({}, {"slug": "../etc"}, {"publicUrl": "http://a b"}, {"port": 80}, {"publicUrl": "http://a.localhost\nX=1"}):
            with self.subTest(change), self.assertRaises(agent.Failed) as caught:
                agent.Agent(self.state).carry_out({**good, **change})
            self.assertEqual("INVALID_WORK", caught.exception.code)

    def test_a_changed_backup_is_recognised(self):
        path = self.state / "database.enc"
        path.write_bytes(b"content")
        before = agent.seal(path, "ab" * 32)
        path.write_bytes(b"contenT")
        self.assertNotEqual(before, agent.seal(path, "ab" * 32))


class MigrationTest(unittest.TestCase):
    def test_shipped_migrations_do_not_interrupt_people(self):
        self.assertEqual([], migrations.check(ROOT / "apps/api/src/main/resources/db/migration"))

    def test_breaking_changes_are_refused(self):
        for sql in ("ALTER TABLE a DROP COLUMN b;", "ALTER TABLE a RENAME COLUMN b TO c;", "ALTER TABLE a ALTER COLUMN b SET NOT NULL;",
                    "ALTER TABLE a ALTER COLUMN b TYPE text;", "ALTER TABLE a ADD COLUMN b text NOT NULL;", "drop table a;", "TRUNCATE a;"):
            with self.subTest(sql):
                self.assertTrue(migrations.problems(sql))

    def test_additions_pass(self):
        for sql in ("ALTER TABLE a ADD COLUMN b text;", "ALTER TABLE a ADD COLUMN b int NOT NULL DEFAULT 0;", "CREATE TABLE a (b text NOT NULL);",
                    "-- never DROP TABLE here\nCREATE INDEX i ON a (b);", "-- contract: 2027.01.10\nALTER TABLE a DROP COLUMN b;",
                    "ALTER TABLE a ADD CONSTRAINT c CHECK (b IS NOT NULL);"):
            with self.subTest(sql):
                self.assertEqual([], migrations.problems(sql))


class ReleaseScanTest(unittest.TestCase):
    def test_only_serious_holes_with_a_fix_stop_a_release(self):
        hole = {"VulnerabilityID": "CVE-1", "PkgName": "libc6", "InstalledVersion": "1", "FixedVersion": "2", "Severity": "HIGH"}
        report = {"Results": [{"Vulnerabilities": [hole, hole, {**hole, "Severity": "LOW"}, {**hole, "FixedVersion": ""}]}, {}]}
        self.assertEqual(["CVE-1 libc6 1 (fixed in 2)"], build_release.vulnerabilities(report))
        self.assertEqual([], build_release.vulnerabilities({}))


class ReleaseFromImagesTest(unittest.TestCase):
    def offer(self, found):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        arguments = ["build_release.py", "--state", folder.name, "--version", "3", "--api-image", "a:1", "--web-image", "w:1"]
        with mock.patch.object(sys, "argv", arguments), mock.patch.object(build_release, "scan", return_value=found), \
                mock.patch.object(build_release.subprocess, "run") as run, mock.patch("builtins.print"):
            try:
                build_release.main()
            except SystemExit:
                pass
        listing = Path(folder.name) / "releases.json"
        return [call.args[0] for call in run.call_args_list], json.loads(listing.read_text(encoding="utf-8")) if listing.exists() else None

    def test_existing_images_get_their_own_names_and_are_not_built_again(self):
        commands, releases = self.offer([])
        self.assertEqual([["docker", "tag", "a:1", "usi-release-api:3"], ["docker", "tag", "w:1", "usi-release-web:3"]], commands)
        self.assertEqual([{"version": "3", "api": "usi-release-api:3", "web": "usi-release-web:3"}], releases)

    def test_existing_images_with_a_fixable_hole_are_not_offered(self):
        self.assertIsNone(self.offer(["CVE-1"])[1])


class ServiceTest(unittest.TestCase):
    def test_agent_service_gets_its_token_as_a_file_and_writes_only_its_folder(self):
        unit = (ROOT / "infra/platform/hdinbox-agent.service").read_text(encoding="utf-8")
        self.assertRegex(unit, r"--token-file /\S+/usi\.platform\.agent-token\n")
        self.assertIn("ProtectSystem=strict", unit)
        self.assertEqual(["ReadWritePaths=/srv/hdinbox/platform"], [line for line in unit.splitlines() if line.startswith("ReadWritePaths")])
        self.assertIn("--console http://127.0.0.1:", unit)


class ComposeTest(unittest.TestCase):
    def test_data_services_are_not_published_and_containers_are_restricted(self):
        text = (ROOT / "infra/platform/compose.environment.yaml").read_text(encoding="utf-8")
        self.assertEqual(1, text.count("ports:"))
        self.assertNotIn("privileged: true", text)
        self.assertNotIn("docker.sock", text)
        self.assertEqual(3, text.count("cap_drop: [ALL]"))
        # Only the entrance joins the network shared between companies.
        self.assertEqual(1, text.count("entrance: {aliases:"))
        self.assertIn("SERVER_SERVLET_SESSION_COOKIE_SECURE: ${USI_PUBLIC_HTTPS:-false}", text)


if __name__ == "__main__":
    unittest.main()
