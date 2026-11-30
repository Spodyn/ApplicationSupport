"""Pin the signed HTTPS archive path used by clean application image builds."""

from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2]


class UbuntuContainerArchiveTests(unittest.TestCase):
    def test_all_ubuntu_package_installs_use_signed_https_and_require_fresh_metadata(self):
        for name, stages in (("api", 2), ("web", 1)):
            dockerfile = (ROOT / f"apps/{name}/Dockerfile").read_text(encoding="utf-8")
            installs = dockerfile.split("apt-get install")[0:-1]
            self.assertEqual(len(installs), stages)
            for install in installs:
                stage = install.rsplit("\nFROM ", 1)[-1]
                with self.subTest(image=name, stage=stage.splitlines()[0]):
                    self.assertIn("https://azure.archive.ubuntu.com/ubuntu/", stage)
                    self.assertIn("(archive|security)", stage)
                    self.assertIn("APT::Update::Error-Mode=any", stage)
                    self.assertIn("/etc/apt/sources.list.d/ubuntu.sources", stage)
                    self.assertNotIn("Verify-Peer=false", stage)
            self.assertNotIn("--allow-unauthenticated", dockerfile)

    def test_web_bootstraps_the_archive_tls_connection_from_a_pinned_ca_bundle(self):
        dockerfile = (ROOT / "apps/web/Dockerfile").read_text(encoding="utf-8")
        self.assertRegex(dockerfile, r"FROM eclipse-temurin:25-jre-noble@sha256:[0-9a-f]{64} AS ubuntu-ca")
        self.assertIn("source=/etc/ssl/certs/ca-certificates.crt", dockerfile)
        self.assertIn("Acquire::https::CaInfo=/tmp/ubuntu-archive-ca.crt", dockerfile)

    def test_disposable_staging_helper_uses_pinned_tls_capable_ubuntu_and_signed_https(self):
        helper = (ROOT / "infra/staging/test_compose.py").read_text(encoding="utf-8")
        self.assertRegex(helper, r'UBUNTU_TEST_HELPER = "eclipse-temurin:25-jre-noble@sha256:[0-9a-f]{64}"')
        self.assertIn("https://azure.archive.ubuntu.com/ubuntu/", helper)
        self.assertIn("APT::Update::Error-Mode=any", helper)
        self.assertNotIn("Verify-Peer=false", helper)
        self.assertNotIn("--allow-unauthenticated", helper)
