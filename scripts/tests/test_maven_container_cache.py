"""Container builds must reuse the existing trusted Maven cache, without credentials."""
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts/testing"))
from prepare_maven_context import prepare


class MavenContainerCacheContractTests(unittest.TestCase):
    def test_api_container_reuses_warmed_artifacts_and_supports_offline_packaging(self):
        dockerfile = (ROOT / "apps/api/Dockerfile").read_text(encoding="utf-8")
        self.assertIn("--mount=type=bind,from=maven-cache", dockerfile)
        self.assertIn("id=usi-api-maven,target=/root/.m2,sharing=locked", dockerfile)
        self.assertIn("--offline", dockerfile)
        self.assertIn("COPY apps/api/src src", dockerfile)
        self.assertIn("distributionSha512Sum=", (ROOT / "apps/api/.mvn/wrapper/maven-wrapper.properties").read_text())

    def test_dependency_payload_survives_without_settings_environment_or_failed_downloads(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            home = root / "maven"
            artifact = home / "repository/example/1"
            artifact.mkdir(parents=True)
            (artifact / "example.jar").write_bytes(b"synthetic-public-artifact")
            for path in [home / "settings.xml", home / ".env", artifact / "settings.xml", artifact / ".env.local", artifact / "example.pom.lastUpdated"]:
                path.write_text("synthetic-private-or-failed-state")
            output = root / "context"
            self.assertEqual(prepare(home, output), 1)
            self.assertEqual((output / "repository/example/1/example.jar").read_bytes(), b"synthetic-public-artifact")
            self.assertEqual([p.name for p in output.rglob("*") if p.is_file()], ["example.jar"])

    def test_missing_or_empty_cache_fails_instead_of_silently_changing_to_online(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            with self.assertRaises(ValueError):
                prepare(root / "maven", root / "output")
            (root / "maven/repository").mkdir(parents=True)
            with self.assertRaises(ValueError):
                prepare(root / "maven", root / "output")
            self.assertFalse((root / "output").exists())

    def test_existing_destination_and_source_overlap_preserve_existing_data(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            home = root / "maven"
            (home / "repository").mkdir(parents=True)
            (home / "repository/public.pom").write_text("public")
            for output in [home / "repository/context", home / "repository", root]:
                with self.subTest(output=output), self.assertRaises(ValueError):
                    prepare(home, output)
            self.assertEqual((home / "repository/public.pom").read_text(), "public")

    def test_cache_link_is_rejected_before_copying_or_creating_output(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            artifact = root / "maven/repository/linked.jar"
            artifact.parent.mkdir(parents=True)
            artifact.write_text("synthetic link target")
            original = Path.is_symlink
            # Exercise the OS link boundary on Windows without granting symlink privileges.
            with patch.object(Path, "is_symlink", lambda path: path == artifact or original(path)):
                with self.assertRaisesRegex(ValueError, "links"):
                    prepare(root / "maven", root / "context")
            self.assertFalse((root / "context").exists())
            self.assertEqual(artifact.read_text(), "synthetic link target")

    def test_ci_and_deployment_warm_before_offline_container_build_without_new_credentials(self):
        for name in [".github/workflows/ci.yml", ".github/workflows/deploy-staging.yml"]:
            workflow = (ROOT / name).read_text(encoding="utf-8")
            self.assertIn("Restore trusted Maven dependency cache", workflow)
            self.assertIn("Warm exact container packaging dependencies", workflow)
            self.assertIn("prepare_maven_context.py", workflow)
            self.assertLess(workflow.index("Warm exact container packaging dependencies"), workflow.index("Prepare dependency-only Docker context"))
        script = (ROOT / "infra/staging/build-images.sh").read_text()
        self.assertIn("USI_MAVEN_OFFLINE=true", script)
        ci = (ROOT / ".github/workflows/ci.yml").read_text()
        self.assertIn('--build-context "maven-cache=$RUNNER_TEMP/usi-maven-context" --build-arg USI_MAVEN_OFFLINE=true', ci)
        deploy = (ROOT / ".github/workflows/deploy-staging.yml").read_text()
        self.assertIn("USI_MAVEN_BUILD_CONTEXT: ${{ runner.temp }}/usi-maven-context", deploy)
        runtime = (ROOT / "apps/api/Dockerfile").read_text().split("FROM eclipse-temurin:25-jre", 1)[1]
        self.assertNotIn("maven-cache", runtime)
        self.assertNotIn(".m2", runtime)


if __name__ == "__main__":
    unittest.main()
