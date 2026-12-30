"""Release smoke must check actual UI assets and anonymous API denial without credentials."""
import base64
import io
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
import urllib.error

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "infra/staging"))
from smoke import check, next_code, totp


class Response:
    status = 200

    def __init__(self, body):
        self.body = body

    def __enter__(self):
        return self

    def __exit__(self, *_):
        pass

    def read(self, _limit):
        return self.body


class StagingSmokeTests(unittest.TestCase):
    def public(self, *, leaked=None, asset=b"fixture", html=None):
        requests = []

        class Client:
            def open(self, request, timeout):
                path = request.full_url.removeprefix("https://staging.example.test")
                requests.append((path, request.data, timeout))
                if path == "/login":
                    return Response(html if html is not None else b'>STAGING</div><script src="/_next/static/fixture.js"></script><link href="/_next/static/fixture.css">')
                if path.startswith("/_next/static/"):
                    return Response(asset)
                if path == leaked:
                    return Response(b'{"items":[]}')
                raise urllib.error.HTTPError(request.full_url, 404 if path == "/actuator/health" or "/platform-agent/" in path or "/provisioning/" in path else 401, "fixture", {}, None)

        with patch("smoke.urllib.request.build_opener", return_value=Client()), patch("smoke.ssl.create_default_context"), patch("sys.stdout", new_callable=io.StringIO), patch.object(Path, "read_text", side_effect=AssertionError("No credential access in public smoke")):
            check("https://staging.example.test")
        return requests

    def test_public_release_smoke_checks_assets_and_denies_each_protected_api_without_a_secret(self):
        requests = self.public()
        self.assertEqual([r[0] for r in requests], ["/login", "/_next/static/fixture.css", "/_next/static/fixture.js", "/actuator/health", "/api/v1/platform-agent/work", "/api/v1/provisioning/state", "/api/v1/auth/me", "/api/v1/cases", "/api/v1/statistics/records"])
        self.assertTrue(all(body is None and timeout == 20 for _, body, timeout in requests))

    def test_any_exposed_protected_api_fails_closed(self):
        for path in ["/api/v1/auth/me", "/api/v1/cases", "/api/v1/statistics/records"]:
            with self.subTest(path=path), self.assertRaises(RuntimeError):
                self.public(leaked=path)

    def test_missing_assets_or_staging_marker_fail(self):
        for arguments in [{"asset": b""}, {"html": b"production"}]:
            with self.subTest(arguments=arguments), self.assertRaises(AssertionError):
                self.public(**arguments)

    def test_invalid_origins_fail_before_network_or_credential_access(self):
        for origin in ["http://staging.example.test", "https://user:pass@staging.example.test", "https://staging.example.test/?token=fixture", "https://staging.example.test/#fragment", "https://staging.example.test/path"]:
            with self.subTest(origin=origin), patch("smoke.urllib.request.build_opener") as opener, self.assertRaises(ValueError):
                check(origin)
            opener.assert_not_called()

    def test_two_factor_codes_follow_the_rfc_6238_vectors(self):
        rfc_example = base64.b32encode(b"1234567890" * 2).decode()
        self.assertEqual([totp(rfc_example, 59), totp(rfc_example, 1111111109), totp(rfc_example, 2000000000)], ["287082", "081804", "279037"])

    def test_a_code_is_never_sent_twice_in_the_same_window(self):
        secret = base64.b32encode(b"1234567890" * 2).decode()
        for used, now, waits in [(1_800_000_003, 1_800_000_029, True), (1_800_000_003, 1_800_000_031, False)]:
            with self.subTest(now=now), tempfile.TemporaryDirectory() as folder:
                clock = [now]
                file = Path(folder) / "secret"
                file.write_text(secret, encoding="utf-8")
                os.utime(file, (used, used))
                with patch("smoke.time.time", lambda: clock[0]), patch("smoke.time.sleep", lambda seconds: clock.__setitem__(0, clock[0] + seconds)):
                    code = next_code(file)
                self.assertEqual(clock[0] > now, waits)
                self.assertEqual(code, totp(secret, 1_800_000_030))
                self.assertGreater(file.stat().st_mtime, 0)

    def test_half_configured_authentication_cannot_be_treated_as_public_success(self):
        for args in [("fixture@example.test", None), (None, Path("never-read"))]:
            with self.subTest(args=args), self.assertRaises(ValueError):
                check("https://staging.example.test", *args)


if __name__ == "__main__":
    unittest.main()
