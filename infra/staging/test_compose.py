#!/usr/bin/env python3
"""Disposable real staging-image acceptance. Never uses developer .env or providers."""
import os
from pathlib import Path
import socket
import subprocess
import sys
import tempfile
import uuid

ROOT = Path(__file__).resolve().parents[2]
UBUNTU_TEST_HELPER = "eclipse-temurin:25-jre-noble@sha256:3c6d7b40c2e78d4a8f4fe00af8165c706b34faf672dc21ff0924e583559ec6c2"
INITIALIZE_TEST_STATE = r"""
sed -E -i \
  -e 's#^URIs: http://(archive|security)\.ubuntu\.com/ubuntu/?$#URIs: https://azure.archive.ubuntu.com/ubuntu/#' \
  -e 's#^URIs: http://ports\.ubuntu\.com/#URIs: https://ports.ubuntu.com/#' \
  /etc/apt/sources.list.d/ubuntu.sources
apt-get -o APT::Update::Error-Mode=any update -qq
apt-get install -y --no-install-recommends python3 openssl age >/dev/null
python3 /source/init_state.py --directory /state --admin-email admin@example.test
"""


def run(*args, **kwargs):
    return subprocess.run(args, check=True, **kwargs)


def port():
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        return listener.getsockname()[1]


def main():
    project = "usi-staging-test-" + uuid.uuid4().hex[:10]
    env = {key: value for key, value in os.environ.items() if not key.startswith(("USI_", "STAGING_", "COMPOSE_"))}
    with tempfile.TemporaryDirectory(prefix=project) as temporary:
        directory = Path(temporary).resolve()
        if directory.parent != Path(tempfile.gettempdir()).resolve() or not directory.name.startswith(project):
            raise ValueError("Unexpected disposable staging directory")
        state = directory / "state"
        state.mkdir()
        # Root helper is restricted to this random disposable directory. On
        # Windows this also supplies the Linux openssl/age tools, without WSL paths.
        run("docker", "run", "--rm", "--mount", f"type=bind,source={state},target=/state", "--mount",
            f"type=bind,source={ROOT / 'infra/staging'},target=/source,readonly", UBUNTU_TEST_HELPER, "bash", "-ec",
            INITIALIZE_TEST_STATE, env=env)
        https_port = port()
        values = {
            "USI_STATE_DIRECTORY": state.as_posix(), "USI_PUBLIC_HOST": f"localhost:{https_port}",
            "USI_SITE_ADDRESS": "https://localhost", "USI_TLS_DIRECTIVE": "tls internal",
            "USI_BIND_ADDRESS": "127.0.0.1", "USI_HTTP_PORT": str(port()), "USI_HTTPS_PORT": str(https_port),
            "STAGING_ADMIN_EMAIL": "admin@example.test", "STAGING_BOOTSTRAP_ENABLED": "true",
            "USI_API_IMAGE": "usi-staging-test-api:local", "USI_WEB_IMAGE": "usi-staging-test-web:local",
            "USI_MINIO_IMAGE": "usi/minio:RELEASE.2025-10-15T17-29-55Z-usi1", "USI_MC_IMAGE": "usi/minio-mc:RELEASE.2025-08-13T08-35-41Z-usi1",
        }
        config = directory / "test.env"

        def save():
            config.write_text("".join(f"{key}={value}\n" for key, value in values.items()), encoding="utf-8")

        save()
        compose = ["docker", "compose", "--project-name", project, "--env-file", str(config), "-f", str(ROOT / "infra/staging/compose.yaml")]
        try:
            run(*compose, "up", "-d", "--wait", "--wait-timeout", "600", env=env)
            # Remove the one-time bootstrap trigger before any restart.
            values["STAGING_BOOTSTRAP_ENABLED"] = "false"
            save()
            run(*compose, "up", "-d", "--wait", "--wait-timeout", "180", "api", env=env)
            caddy = subprocess.check_output([*compose, "ps", "-q", "caddy"], env=env, text=True).strip()
            ca = directory / "caddy-ca.crt"
            run("docker", "cp", f"{caddy}:/data/caddy/pki/authorities/local/root.crt", str(ca), env=env)
            smoke = [sys.executable, str(ROOT / "infra/staging/smoke.py"), "--origin", f"https://localhost:{https_port}",
                     "--email", "admin@example.test", "--password-file", str(state / "core/bootstrap-admin-password"), "--ca-file", str(ca),
                     "--two-factor-file", str(directory / "smoke-two-factor")]
            if os.name == "posix" and os.geteuid() != 0:
                smoke = ["sudo", *smoke]
            run(*smoke, env=env)
            run(sys.executable, str(ROOT / "infra/staging/smoke.py"), "--origin", f"https://localhost:{https_port}", "--public-only", "--ca-file", str(ca), env=env)
            # Verify the mounted MinIO key/CA with real encrypted object I/O.
            object_check = '''mc alias set staging https://minio:9000 "$(cat /run/usi-core/usi.object-storage.access-key)" "$(cat /run/usi-core/usi.object-storage.secret-key)" >/dev/null
printf test-only-persistent-object | mc pipe staging/usi-attachments-staging/staging-test.txt >/dev/null
test "$(mc cat staging/usi-attachments-staging/staging-test.txt)" = test-only-persistent-object'''
            run(*compose, "run", "--rm", "--no-deps", "--entrypoint", "/bin/sh", "minio-init", "-ec", object_check, env=env)
            run(*compose, "down", env=env)
            run(*compose, "up", "-d", "--wait", "--wait-timeout", "300", env=env)
            run(*smoke, env=env)
            run(sys.executable, str(ROOT / "infra/staging/smoke.py"), "--origin", f"https://localhost:{https_port}", "--public-only", "--ca-file", str(ca), env=env)
            count = subprocess.check_output([*compose, "exec", "-T", "postgres", "psql", "-U", "usi_staging", "-d", "usi_staging", "-Atc", "SELECT count(*) FROM users"], env=env, text=True).strip()
            if count != "1":
                raise AssertionError("Restart duplicated/lost the bootstrap administrator")
            read_object = object_check.splitlines()[0] + '\ntest "$(mc cat staging/usi-attachments-staging/staging-test.txt)" = test-only-persistent-object'
            run(*compose, "run", "--rm", "--no-deps", "--entrypoint", "/bin/sh", "minio-init", "-ec", read_object, env=env)
            print("PASS: real staging images, TLS/CA, login/API/STOMP, one-time bootstrap, container recreation, persistent DB/objects/ACME.")
        except Exception:
            run(*compose, "ps", "--all", env=env)
            subprocess.run([*compose, "logs", "--no-log-prefix", "--tail", "80", "api", "minio", "minio-init", "rabbitmq", "clamav"], env=env, check=False)
            raise
        finally:
            # This project name is generated here and cannot refer to the local or VPS stack.
            if not project.startswith("usi-staging-test-"):
                raise AssertionError("Refusing cleanup outside disposable project")
            run(*compose, "down", "--volumes", "--remove-orphans", env=env)
            if os.name == "posix" and os.geteuid() != 0:
                # Restore ownership of only the verified disposable helper output.
                run("sudo", "chown", "-R", f"{os.getuid()}:{os.getgid()}", str(state), env=env)


if __name__ == "__main__":
    main()
