"""Server boundaries: private services, mounted secrets and no deployment from GitHub."""
import json
import os
import re
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "infra/staging"))
from init_state import initialize

IMAGES = ("api", "web", "minio", "mc")


class StagingStateTests(unittest.TestCase):
    def test_state_reinitialization_preserves_credentials_and_ca(self):
        def tool(args, **kwargs):
            for option in ("-keyout", "-out", "-o"):
                if option in args:
                    Path(args[args.index(option) + 1]).write_text("test-only-generated-material", encoding="utf-8")
        with tempfile.TemporaryDirectory() as directory, patch("init_state.subprocess.run", side_effect=tool), patch("init_state.os.chown", create=True):
            state = Path(directory) / "state"
            initialize(state, "admin@example.test")
            before = {str(p.relative_to(state)): p.read_bytes() for p in state.rglob("*") if p.is_file()}
            initialize(state, "admin@example.test")
            after = {str(p.relative_to(state)): p.read_bytes() for p in state.rglob("*") if p.is_file()}
            self.assertEqual(before, after)
            self.assertGreaterEqual(len((state / "core/bootstrap-admin-password").read_text().strip()), 12)

    def test_state_rejects_email_injection(self):
        with tempfile.TemporaryDirectory() as directory, self.assertRaises(ValueError):
            initialize(Path(directory) / "state", "admin@example.test\nUSI_API_IMAGE=attacker")


class StagingWorkflowBoundaryTests(unittest.TestCase):
    def test_windows_checkout_keeps_linux_entrypoint_shebang(self):
        content = subprocess.check_output(["git", "-c", "core.autocrlf=true", "cat-file", "--filters", "HEAD:infra/staging/api-entrypoint.sh"], cwd=ROOT)
        self.assertTrue(content.startswith(b"#!/bin/sh\n"), "Windows checkout must not turn the container shebang into /bin/sh\\r")

    def test_github_only_checks_the_code_and_never_deploys_it(self):
        # The former server is gone (DEC-STAGING-SERVER-001): a merge to main must not reach any server.
        for workflow in (ROOT / ".github/workflows").glob("*.y*ml"):
            content = workflow.read_text(encoding="utf-8")
            with self.subTest(workflow=workflow.name):
                self.assertNotIn("STAGING_", content)
                self.assertNotRegex(content, r"wg-quick|ssh -|docker push")
        for name in ("infra/staging", "docs"):
            for path in (ROOT / name).rglob("*"):
                if path.is_file() and path.suffix in {".md", ".yaml", ".py", ".sh", ""}:
                    self.assertNotIn("158.220." + "75.88", path.read_text(encoding="utf-8"), path.name)

    def test_required_ci_enforces_container_scan(self):
        self.assertIn("scan_images.py", (ROOT / ".github/workflows/ci.yml").read_text(encoding="utf-8"))
        scanner = (ROOT / "infra/staging/scan_images.py").read_text(encoding="utf-8")
        self.assertIn('"HIGH,CRITICAL"', scanner)
        self.assertNotIn("--ignore-unfixed", scanner)
        self.assertNotIn("docker.sock", scanner)


class StagingComposeTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        # Explicit clean env prevents Compose from consulting any local .env.
        with tempfile.TemporaryDirectory() as directory:
            env_file = Path(directory) / "staging.env"
            env_file.write_text("USI_PUBLIC_HOST=staging.example.test\nUSI_STATE_DIRECTORY=" + Path(directory).as_posix() + "\n" + "".join(
                f"USI_{name.upper()}_IMAGE=hdinbox/{name}@sha256:{'c' * 64}\n" for name in IMAGES), encoding="utf-8")
            process_env = {key: value for key, value in os.environ.items() if not key.startswith(("USI_", "COMPOSE_", "STAGING_"))}
            cls.model = json.loads(subprocess.check_output(["docker", "compose", "--env-file", str(env_file), "-f", str(ROOT / "infra/staging/compose.yaml"), "config", "--format", "json"], env=process_env, text=True))
            with env_file.open("a", encoding="utf-8") as target:
                target.write("USI_COMPANY_DOMAIN=example.test\n")
            cls.companies = json.loads(subprocess.check_output(["docker", "compose", "--env-file", str(env_file), "-f", str(ROOT / "infra/staging/compose.yaml"),
                "-f", str(ROOT / "infra/staging/compose.companies.yaml"), "config", "--format", "json"], env=process_env, text=True))

    def test_only_caddy_has_published_ports(self):
        self.assertEqual({name for name, service in self.model["services"].items() if service.get("ports")}, {"caddy"})
        self.assertEqual({p["target"] for p in self.model["services"]["caddy"]["ports"]}, {80, 443})
        self.assertTrue(self.model["networks"]["data"]["internal"])

    def test_companies_open_nothing_new_to_the_network(self):
        services = self.companies["services"]
        self.assertEqual({name for name, service in services.items() if service.get("ports")}, {"caddy", "api", "clamav"})
        self.assertEqual([("127.0.0.1", 8080)], [(p["host_ip"], p["target"]) for p in services["api"]["ports"]])
        self.assertEqual([("172.17.0.1", 3310)], [(p["host_ip"], p["target"]) for p in services["clamav"]["ports"]])
        self.assertEqual(["caddy"], [name for name, service in services.items() if "companies" in service["networks"]])
        self.assertTrue(self.companies["networks"]["companies"]["external"])
        self.assertEqual("https://{slug}.example.test", services["api"]["environment"]["USI_PLATFORM_ENVIRONMENT_URL"])
        self.assertNotIn("USI_PLATFORM_ENVIRONMENT_URL", self.model["services"]["api"]["environment"])

    def test_certificates_are_requested_only_for_existing_companies(self):
        caddy = (ROOT / "infra/staging/Caddyfile").read_text(encoding="utf-8")
        self.assertIn("ask http://127.0.0.1:9180/", caddy)
        self.assertEqual(1, caddy.count("    on_demand\n"))
        block = caddy.split("http://127.0.0.1:9180 {", 1)[1]
        self.assertIn("bind 127.0.0.1", block)
        self.assertIn("usi-env-{re.company.1}:80", block)

    def test_api_uses_mounted_secrets_and_verified_private_tls(self):
        api = self.model["services"]["api"]
        self.assertEqual(api["environment"]["SPRING_PROFILES_ACTIVE"], "staging")
        self.assertEqual(api["environment"]["USI_OBJECT_STORAGE_ENDPOINT"], "https://minio:9000")
        self.assertEqual(api["environment"]["USI_CORE_SECRETS_DIRECTORY"], "/run/usi-core/")
        self.assertFalse(any(name.endswith(("PASSWORD", "SECRET_KEY", "BOT_TOKEN")) for name in api["environment"]))
        self.assertTrue(api["read_only"])
        mounted = {mount["target"]: mount for mount in api["volumes"]}
        self.assertEqual(set(mounted), {"/run/usi-core", "/run/usi-integrations", "/run/usi-trust", "/run/usi-addons", "/run/usi-telegram"})
        self.assertTrue(all(mounted[path].get("read_only") for path in ("/run/usi-core", "/run/usi-integrations", "/run/usi-trust", "/run/usi-addons")))
        self.assertEqual(mounted["/run/usi-telegram"]["type"], "volume")
        self.assertEqual(mounted["/run/usi-telegram"]["source"], "telegram_sessions")
        self.assertFalse(mounted["/run/usi-telegram"].get("read_only", False))

    def test_every_provider_callback_uses_the_configured_public_host(self):
        api = self.model["services"]["api"]["environment"]
        for name in ("SLACK", "TEAMS", "TELEGRAM", "WHATSAPP"):
            self.assertTrue(api[f"USI_{name}_CALLBACK_URL"].startswith("https://staging.example.test/api/v1/"), name)
        self.assertEqual(self.model["services"]["caddy"]["environment"]["USI_SITE_ADDRESS"], "staging.example.test")
        self.assertEqual(api["USI_PLATFORM_ENABLED"], "false")
        self.assertNotIn("USI_PLATFORM_REQUIRE_TWO_FACTOR", api)

    def test_service_endpoints_are_not_reachable_from_the_network(self):
        private = next(line for line in (ROOT / "infra/staging/Caddyfile").read_text(encoding="utf-8").splitlines() if "@private path" in line)
        for path in ("/actuator/*", "/api/v1/provisioning/*", "/api/v1/platform-agent/*"):
            self.assertIn(path, private)
        lines = (ROOT / "infra/staging/Caddyfile").read_text(encoding="utf-8")
        self.assertLess(lines.index("handle @private {"), lines.index("handle @backend {"))

    def test_second_name_only_redirects_and_is_off_by_default(self):
        caddy = (ROOT / "infra/staging/Caddyfile").read_text(encoding="utf-8")
        block = caddy.split("{$USI_REDIRECT_ADDRESS:http://redirect.invalid} {", 1)[1].split("\n}\n", 1)[0]
        self.assertIn("redir https://{$USI_PUBLIC_HOST}{uri} 302", block)
        self.assertNotIn("reverse_proxy", block)
        self.assertEqual(self.model["services"]["caddy"]["environment"]["USI_REDIRECT_ADDRESS"], "http://redirect.invalid")

    def test_data_and_acme_state_are_persistent(self):
        self.assertEqual(set(self.model["volumes"]), {"postgres_data", "rabbitmq_data", "minio_data", "clamav_data", "caddy_data", "caddy_config", "telegram_sessions"})
        self.assertEqual(self.model["services"]["api"]["environment"]["STAGING_BOOTSTRAP_ENABLED"] if "STAGING_BOOTSTRAP_ENABLED" in self.model["services"]["api"]["environment"] else self.model["services"]["api"]["environment"]["USI_BOOTSTRAP_ADMIN_ENABLED"], "false")


if __name__ == "__main__":
    unittest.main()
