"""The compiled TDLib library is reused only for an identical pinned build, with a working cold build."""
from pathlib import Path
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "infra/staging"))
import tdlib_cache

DOCKERFILE = (ROOT / "apps/api/Dockerfile").read_text(encoding="utf-8")


def fake_build(calls):
    def build(command):
        calls.append(command)
        destination = Path(command[command.index("--output") + 1].split("dest=", 1)[1])
        (destination / "out").mkdir(parents=True, exist_ok=True)
        for name in tdlib_cache.ARTIFACTS:
            (destination / name).write_bytes(b"synthetic " + name.encode())
    return build


class TdlibCacheKeyTests(unittest.TestCase):
    def test_key_changes_with_source_base_image_configuration_and_architecture(self):
        key = tdlib_cache.cache_key(DOCKERFILE, "x86_64")
        base = DOCKERFILE.split("AS tdlib-build", 1)[0].rsplit("@sha256:", 1)[1][:16]
        for old, new in [
            ("b29c8c09a51ca05c7e74b075be5a275c597a0e32", "0" * 40),
            ("-DCMAKE_BUILD_TYPE=Release", "-DCMAKE_BUILD_TYPE=Debug"),
            (base, "f" * 16),
            ("libssl-dev", "libssl-dev extra-dev"),
        ]:
            with self.subTest(change=old):
                self.assertIn(old, DOCKERFILE)
                self.assertNotEqual(tdlib_cache.cache_key(DOCKERFILE.replace(old, new, 1), "x86_64"), key)
        self.assertNotEqual(tdlib_cache.cache_key(DOCKERFILE, "aarch64"), key)

    def test_key_ignores_application_stages_and_checkout_line_endings(self):
        key = tdlib_cache.cache_key(DOCKERFILE, "x86_64")
        changed = DOCKERFILE.replace("COPY apps/api/src src", "COPY apps/api/src application-source")
        self.assertEqual(tdlib_cache.cache_key(changed, "x86_64"), key)
        self.assertEqual(tdlib_cache.cache_key(DOCKERFILE.replace("\n", "\r\n"), "x86_64"), key)

    def test_missing_stage_definition_fails_closed(self):
        with self.assertRaises(ValueError):
            tdlib_cache.cache_key(DOCKERFILE.replace("AS tdlib-build", "AS other"), "x86_64")


class TdlibCacheDirectoryTests(unittest.TestCase):
    def test_cold_build_then_exact_reuse_then_rebuild_for_new_key_or_altered_artifact(self):
        with tempfile.TemporaryDirectory() as directory:
            cache, calls = Path(directory) / "tdlib", []
            self.assertFalse(tdlib_cache.ensure(cache, "key-1", fake_build(calls)))
            self.assertTrue(tdlib_cache.ensure(cache, "key-1", fake_build(calls)))
            self.assertEqual(len(calls), 1)
            self.assertEqual(calls[0][:4], ["docker", "build", "--target", "tdlib"])
            self.assertFalse(tdlib_cache.ensure(cache, "key-2", fake_build(calls)))
            (cache / "out/libtdjson.so").write_bytes(b"altered")
            self.assertFalse(tdlib_cache.ensure(cache, "key-2", fake_build(calls)))
            self.assertEqual(len(calls), 3)

    def test_build_without_artifacts_never_records_a_reusable_cache(self):
        with tempfile.TemporaryDirectory() as directory:
            cache = Path(directory) / "tdlib"
            with self.assertRaises(ValueError):
                tdlib_cache.ensure(cache, "key", lambda command: None)
            self.assertFalse(tdlib_cache.reusable(cache, "key"))

    def test_repository_directories_are_never_cleared(self):
        for target in [ROOT, ROOT / "apps", ROOT.parent]:
            with self.subTest(target=target), self.assertRaises(ValueError):
                tdlib_cache.ensure(target, "key", lambda command: self.fail("must not build"))


class TdlibCacheWiringTests(unittest.TestCase):
    def test_runtime_image_copies_from_the_replaceable_stage(self):
        self.assertIn("FROM scratch AS tdlib\nCOPY --from=tdlib-build /out/ /out/", DOCKERFILE.replace("\r\n", "\n"))
        self.assertIn("COPY --from=tdlib /out/libtdjson.so /out/TDLib-LICENSE /opt/usi/", DOCKERFILE)

    def test_ci_and_deployment_restore_the_exact_key_with_pinned_actions(self):
        for name in [".github/workflows/ci.yml", ".github/workflows/deploy-staging.yml"]:
            with self.subTest(workflow=name):
                workflow = (ROOT / name).read_text(encoding="utf-8")
                self.assertIn('tdlib_cache.py key >> "$GITHUB_OUTPUT"', workflow)
                self.assertRegex(workflow, r"actions/cache/restore@[0-9a-f]{40}")
                self.assertRegex(workflow, r"actions/cache/save@[0-9a-f]{40}")
                self.assertIn("key: ${{ steps.tdlib.outputs.key }}", workflow)
                self.assertNotIn("restore-keys", workflow)
                self.assertNotIn("pull_request_target", workflow)
        ci = (ROOT / ".github/workflows/ci.yml").read_text(encoding="utf-8")
        self.assertIn('--build-context "tdlib=$RUNNER_TEMP/usi-tdlib"', ci)
        script = (ROOT / "infra/staging/build-images.sh").read_text(encoding="utf-8")
        self.assertIn('tdlib_cache.py ensure "$USI_TDLIB_BUILD_CONTEXT"', script)
        self.assertIn('--build-context "tdlib=$USI_TDLIB_BUILD_CONTEXT"', script)


if __name__ == "__main__":
    unittest.main()
