#!/usr/bin/env python3
"""Server agent (DEC-PLATFORM-001): carries out what the owner requests in the console.

It is the only program with access to Docker. It asks the console for work, runs a fixed set of operations for one
company's environment and reports back. Every value from the console is validated again here and none reaches a shell.
Only the standard library is used.

  agent.py --state DIR --console http://127.0.0.1:8082 --token-file FILE      serve
  agent.py --state DIR restore SLUG BACKUP                                    put a backup in place of current data
"""
import argparse
import hashlib
import hmac
import json
import logging
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import tempfile
import threading
import time
import urllib.error
import urllib.request

HERE = Path(__file__).resolve().parent
LOG = logging.getLogger("usi-agent")
SLUG = re.compile(r"[a-z][a-z0-9-]{1,29}[a-z0-9]")
RELEASE = re.compile(r"[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
URL = re.compile(r"https?://[a-z0-9.-]+(:\d{1,5})?")
BACKUP = re.compile(r"\d{8}T\d{6}Z")
COLOURS = ("blue", "green")
KEEP_BACKUPS = 14
DEFAULTS = {
    # The owner's Gemini key and whether infra/staging/compose.gemini.yaml passes requests on. Without a file companies have no AI.
    "geminiKeyFile": None, "geminiRelay": False,
    "bind": "127.0.0.1", "scannerHost": "host.docker.internal", "scannerPort": 3310,
    # A Docker network shared with the server's public entrance, which then leads https://<slug>.<domain> here.
    "entranceNetwork": None,
    "postgresImage": "postgres:18.7@sha256:5bf055c7e002b432aea71501b03b09c53097f68e4456a87529efb48637fae579",
    "rabbitmqImage": "rabbitmq:4.3.9-management@sha256:4dd5091df47a8845d0f25425ffed8597a19921d60921d262709cead0405167f0",
    "caddyImage": "caddy:2.11.9-alpine@sha256:003a97808e781aa9f7e75cc2f43d34d461099031faf5e20faefb9f61126836f0",
    "minioImage": "usi/minio:RELEASE.2025-10-15T17-29-55Z-usi1", "mcImage": "usi/minio-mc:RELEASE.2025-08-13T08-35-41Z-usi1",
}


class Failed(Exception):
    """An operation stopped; the code is shown to the owner, the details stay in this log."""

    def __init__(self, code):
        super().__init__(code)
        self.code = code


def public_https(url):
    return url.startswith("https://")


def other(colour):
    return COLOURS[1 - COLOURS.index(colour)]


def write(path, text, mode=0o600):
    """Replaces a file in one step, so a crash never leaves half of it."""
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_name(path.name + ".new")
    temporary.write_text(text, encoding="utf-8", newline="\n")
    os.chmod(temporary, mode)
    os.replace(temporary, path)


def proxy_config(active, fallback, behind_proxy=False):
    """The entrance of one environment. Pages opened before an update may still ask for the previous version's files."""
    # The public entrance replaces what a visitor claims about their address, so its headers can be believed.
    trusted = """
    servers {
        trusted_proxies static private_ranges
        trusted_proxies_strict
    }""" if behind_proxy else ""
    missing = f"""
            @missing status 404
            handle_response @missing {{
                reverse_proxy web-{fallback}:3000
            }}""" if fallback else ""
    return f"""{{
    auto_https off
    grace_period 30s{trusted}
}}
:80 {{
    encode zstd gzip
    header -Server
    # Service endpoints are for the agent inside the server, never for the network.
    @private path /actuator /actuator/* /api/v1/provisioning /api/v1/provisioning/* /api/v1/platform /api/v1/platform/* /api/v1/platform-agent /api/v1/platform-agent/*
    handle @private {{
        respond 404
    }}
    @backend path /api /api/* /ws /ws/*
    handle @backend {{
        header Cache-Control no-store
        header X-Content-Type-Options nosniff
        reverse_proxy api-{active}:8080 {{
            header_up -Forwarded
            lb_try_duration 5s
        }}
    }}
    @assets path /_next/static/*
    handle @assets {{
        reverse_proxy web-{active}:3000 {{
            lb_try_duration 5s{missing}
        }}
    }}
    handle {{
        reverse_proxy web-{active}:3000 {{
            lb_try_duration 5s
        }}
    }}
}}
"""


def curl_config(token, path, body=None):
    """Passed on stdin, so neither the token nor an e-mail address appears among process arguments."""
    lines = [f'url = "http://127.0.0.1:8080{path}"', f'header = "Authorization: Bearer {token}"', "silent", "max-time = 20",
             'write-out = "\\n%{http_code}"']
    if body is not None:
        data = json.dumps(body).replace("\\", "\\\\").replace('"', '\\"')
        lines += ['header = "Content-Type: application/json"', f'data = "{data}"']
    return "\n".join(lines) + "\n"


class Environment:
    def __init__(self, state, slug, settings):
        if not SLUG.fullmatch(slug):
            raise Failed("INVALID_WORK")
        self.slug = slug
        self.settings = settings
        self.root = state / "environments" / slug
        self.project = f"usi-env-{slug}"
        self.file = self.root / "environment.json"
        self.ai_limit = None
        self.provided_mail = None

    def load(self):
        return json.loads(self.file.read_text(encoding="utf-8")) if self.file.exists() else None

    def save(self, data):
        write(self.file, json.dumps(data, indent=2) + "\n")

    # ---- files ------------------------------------------------------------------------------------------------

    def prepare(self, port, url):
        """Creates passwords and the recovery key once; an existing value is never replaced."""
        for name in ("core", "integrations", "proxy", "backups", "recovery"):
            folder = self.root / name
            folder.mkdir(parents=True, exist_ok=True)
            self.protect(folder, 0o750 if name in ("core", "integrations") else 0o755 if name == "proxy" else 0o700)
        values = {
            "USI_DATABASE_USERNAME": "usi", "USI_DATABASE_PASSWORD": secrets.token_hex(32),
            "USI_RABBITMQ_USERNAME": "usi", "USI_RABBITMQ_PASSWORD": secrets.token_hex(32),
            "USI_OBJECT_STORAGE_ACCESS_KEY": "usi-" + secrets.token_hex(6), "USI_OBJECT_STORAGE_SECRET_KEY": secrets.token_hex(32),
            "USI_PAGINATION_CURSOR_SIGNING_KEY": secrets.token_hex(32), "usi.provisioning.token": secrets.token_hex(32),
        }
        for name, value in values.items():
            path = self.root / "core" / name
            if not path.exists():
                write(path, value)
            self.protect(path, 0o640)
        key, certificate = self.root / "recovery/backup.key", self.root / "recovery/backup.crt"
        if not certificate.exists():
            self.container(["-v", f"{self.root.as_posix()}/recovery:/out"], "umask 077; openssl req -x509 -newkey rsa:3072 -nodes "
                           "-days 36500 -subj '/CN=USI backup' -keyout /out/backup.key -out /out/backup.crt 2>/dev/null", network="none")
        if not key.exists():
            raise Failed("RECOVERY_KEY_MISSING")
        if self.load() is None:
            self.save({"active": "blue", "release": None, "previousRelease": None, "running": False, "port": port, "url": url})

    @staticmethod
    def protect(path, mode):
        os.chmod(path, mode)
        if os.name == "posix" and os.geteuid() == 0:
            os.chown(path, 0, 10001)

    def share_gemini(self, lines):
        """The key is copied before a version starts, so a changed key arrives with the next start or update."""
        if self.settings["geminiKeyFile"]:
            path = self.root / "core/usi.ai.gemini-api-key"
            write(path, Path(self.settings["geminiKeyFile"]).read_text(encoding="utf-8").strip())
            self.protect(path, 0o640)
        if self.settings["geminiRelay"]:
            lines.update(USI_GEMINI_URL="https://generativelanguage.googleapis.com:8443", USI_GEMINI_HOST="generativelanguage.googleapis.com")

    def write_variables(self, data, images):
        s = self.settings
        lines = {
            "USI_STATE": self.root.as_posix(), "USI_PUBLIC_URL": data["url"],
            # Providers accept only HTTPS; a plain local address simply never receives their calls.
            "USI_CALLBACK_URL": "https://" + data["url"].split("://", 1)[1], "USI_PORT": data["port"], "USI_BIND": s["bind"],
            "USI_SCANNER_HOST": s["scannerHost"], "USI_SCANNER_PORT": s["scannerPort"], "USI_POSTGRES_IMAGE": s["postgresImage"],
            "USI_RABBITMQ_IMAGE": s["rabbitmqImage"], "USI_CADDY_IMAGE": s["caddyImage"], "USI_MINIO_IMAGE": s["minioImage"],
            "USI_MC_IMAGE": s["mcImage"],
            # On an HTTPS address the session never travels unencrypted and administrators need the second step.
            "USI_PUBLIC_HTTPS": str(public_https(data["url"])).lower(),
        }
        if s["entranceNetwork"]:
            lines.update(USI_ENTRANCE_NETWORK=s["entranceNetwork"], USI_ENTRANCE_SHARED="true")
        self.share_gemini(lines)
        for colour in COLOURS:
            lines[f"USI_API_{colour.upper()}"] = images[colour]["api"]
            lines[f"USI_WEB_{colour.upper()}"] = images[colour]["web"]
        write(self.root / "variables.env", "".join(f"{name}={value}\n" for name, value in lines.items()))

    # ---- docker -----------------------------------------------------------------------------------------------

    def compose(self, *arguments, code="SERVICES_FAILED", timeout=420, stdin=None, capture=False, check=True):
        command = ["docker", "compose", "-p", self.project, "--env-file", str(self.root / "variables.env"),
                   "-f", str(HERE / "compose.environment.yaml"), *arguments]
        return run(command, code, timeout, stdin, capture, check)

    def container(self, options, script, network=None, code="BACKUP_FAILED", timeout=3600):
        """Runs a script in a throwaway PostgreSQL container, which brings bash, tar and OpenSSL."""
        # The entrypoint is replaced, so no database starts by itself; the script arrives on stdin.
        run(["docker", "run", "--rm", "-i", "--network", network or f"{self.project}_data", "--security-opt", "no-new-privileges:true",
             "--entrypoint", "bash", *options, self.settings["postgresImage"], "-s"], code, timeout, script.replace("\r\n", "\n"))

    def request(self, colour, path, body=None, code="ENVIRONMENT_NOT_RUNNING"):
        token = (self.root / "core/usi.provisioning.token").read_text(encoding="utf-8").strip()
        answer = self.compose("exec", "-T", f"api-{colour}", "curl", "--config", "-", code=code, timeout=40,
                              stdin=curl_config(token, path, body), capture=True)
        text, _, status = answer.rpartition("\n")
        if status.strip() != "200":
            LOG.warning("%s answered %s to %s", self.project, status.strip(), path)
            raise Failed(code)
        return json.loads(text)

    def outside(self, path):
        """What a visitor gets through the entrance; 0 when nobody answers."""
        try:
            with urllib.request.urlopen(f"http://127.0.0.1:{self.load()['port']}{path}", timeout=5) as response:
                return response.status
        except urllib.error.HTTPError as error:
            return error.code
        except OSError:
            return 0

    def serving(self):
        # 401 proves that the application and its session store answered; no account is needed.
        return self.outside("/login") == 200 and self.outside("/api/v1/auth/me") == 401

    def watch(self, seconds):
        """The entrance has to answer without a single miss for the whole time."""
        until = time.monotonic() + seconds
        while time.monotonic() < until:
            if not self.serving():
                return False
            time.sleep(1)
        return True

    def route(self, active, fallback=None):
        write(self.root / "proxy/Caddyfile", proxy_config(active, fallback, public_https(self.load()["url"])), 0o644)

    def reload(self):
        self.compose("exec", "-T", "caddy", "caddy", "reload", "--config", "/etc/usi/Caddyfile", "--adapter", "caddyfile", timeout=60)

    def start_services(self):
        self.compose("up", "--detach", "--wait", "--wait-timeout", "300", "postgres", "rabbitmq", "minio")
        self.compose("run", "--rm", "--no-deps", "minio-init", timeout=120)

    def start_version(self, colour):
        self.compose("up", "--detach", "--no-deps", "--wait", "--wait-timeout", "300", f"api-{colour}", f"web-{colour}",
                     code="VERSION_UNHEALTHY")

    # ---- operations -------------------------------------------------------------------------------------------

    def create(self, work, releases, step):
        step("PREPARING")
        release = work["payload"]["release"]
        images = image_names(releases, release)
        self.prepare(work["port"], work["publicUrl"])
        data = self.load()
        data["release"] = release
        self.save(data)
        self.start(data, {"blue": images, "green": images}, step)

    def start(self, data, images, step):
        active = data["active"]
        step("STARTING_SERVICES")
        self.write_variables(data, images)
        self.start_services()
        step("STARTING_VERSION")
        try:
            self.start_version(active)
        except Failed:
            self.compose("stop", f"api-{active}", f"web-{active}", check=False)
            raise
        self.route(active)
        self.compose("up", "--detach", "--no-deps", "caddy")
        self.reload_when_ready()
        step("CHECKING_VERSION")
        if not wait_until(self.serving, 60):
            raise Failed("VERSION_UNHEALTHY")
        data["running"] = True
        self.save(data)

    def reload_when_ready(self):
        if not wait_until(lambda: self.compose("exec", "-T", "caddy", "caddy", "version", timeout=30, check=False) == 0, 30):
            raise Failed("SERVICES_FAILED")
        self.reload()

    def replace(self, work, releases, step):
        """Update and rollback: the next version starts beside the current one and takes over only when it answers."""
        data = self.current()
        target = work["payload"]["release"]
        old = data["active"]
        new = other(old)
        if data["release"] == target:  # the agent stopped after the switch; only the cleanup is left
            self.compose("stop", f"api-{new}", check=False)
            return
        step("PREPARING")
        images = {new: image_names(releases, target), old: image_names(releases, data["release"])}
        step("BACKING_UP")
        self.backup(step)
        step("STARTING_VERSION")
        self.write_variables(data, images)
        try:
            self.start_version(new)
            step("CHECKING_VERSION")
            self.request(new, "/api/v1/provisioning/status", code="VERSION_UNHEALTHY")
        except Failed:
            self.compose("stop", f"api-{new}", f"web-{new}", check=False)
            raise
        step("SWITCHING")
        try:
            self.route(new, fallback=old)
            self.reload()
            if not self.watch(15):
                raise Failed("VERSION_UNHEALTHY")
        except Failed:
            step("RESTORING_PREVIOUS")
            self.route(old)
            self.reload()
            self.compose("stop", f"api-{new}", f"web-{new}", check=False)
            raise
        data.update(active=new, release=target, previousRelease=data["release"])
        self.save(data)
        step("STOPPING_PREVIOUS")
        # Background work passes to the new version when the old one lets go of its lock. Its web files stay available.
        self.compose("stop", f"api-{old}")
        if not self.watch(10):
            LOG.error("%s does not answer steadily after the update", self.project)

    def current(self):
        data = self.load()
        if not data or not data["running"]:
            raise Failed("ENVIRONMENT_NOT_RUNNING")
        return data

    def resume(self, releases, step):
        data = self.load()
        if not data or not data["release"]:
            raise Failed("ENVIRONMENT_NOT_RUNNING")
        images = image_names(releases, data["release"])
        self.start(data, {"blue": images, "green": images}, step)

    def stop(self, step):
        step("STOPPING")
        data = self.load()
        if not data:
            raise Failed("ENVIRONMENT_NOT_RUNNING")
        self.compose("stop")
        data["running"] = False
        self.save(data)

    def delete(self, step):
        """Removes everything one archived company had here, its backups included. Safe to repeat after a failure."""
        data = self.load()
        if data and data["running"]:
            raise Failed("ENVIRONMENT_RUNNING")  # only an archived company, already stopped, can be deleted
        step("DELETING")
        if (self.root / "variables.env").exists():
            self.compose("down", "--volumes", "--remove-orphans", code="DELETE_FAILED")
        left = run(["docker", "volume", "ls", "--quiet", "--filter", f"label=com.docker.compose.project={self.project}"],
                   "DELETE_FAILED", 60, None, True).split()
        if left:
            raise Failed("DELETE_FAILED")
        if self.root.exists():
            try:
                shutil.rmtree(self.root)
            except OSError as error:
                LOG.error("%s: files were not removed: %s", self.project, type(error).__name__)
                raise Failed("DELETE_FAILED") from error
        LOG.info("%s: data, files and backups deleted", self.project)

    def enter(self, work, step):
        """DEC-SUPERADMIN-COMPANY-ACCESS-001: a one-time token that opens this company for the superadmin."""
        step("OPENING")
        answer = self.request(self.current()["active"], "/api/v1/provisioning/entry",
                              {"personId": work["payload"]["personId"], "fullName": work["payload"]["name"]}, code="ENTRY_REJECTED")
        return {"activationToken": answer["token"], "activationExpiresAt": answer["expiresAt"]}

    def invite(self, work, step):
        step("INVITING")
        if work["payload"].get("mail") == "true":
            # The heartbeat brings the mail server; without it the link still appears in the console.
            wait_until(lambda: self.request(self.current()["active"], "/api/v1/provisioning/status").get("providedMail") != "off", 45)
        answer = self.request(self.current()["active"], "/api/v1/provisioning/admins",
                              {"email": work["payload"]["email"], "fullName": work["payload"]["name"]}, code="INVITATION_REJECTED")
        return {"activationToken": answer["token"], "activationExpiresAt": answer["expiresAt"]}

    def backup(self, step):
        """Encrypted copy of the database, files and passwords, accepted only after it was restored successfully."""
        folder = self.root / "backups"
        name = time.strftime("%Y%m%dT%H%M%SZ", time.gmtime())
        partial = folder / (name + ".partial")
        partial.mkdir()
        passphrase = secrets.token_hex(32)
        try:
            with tempfile.TemporaryDirectory(dir=self.root / "recovery") as work:
                write(Path(work) / "passphrase", passphrase)
                shutil.copyfile(self.root / "recovery/backup.crt", Path(work) / "backup.crt")
                self.container([
                    "-v", f"{Path(work).as_posix()}:/work:ro", "-v", f"{partial.as_posix()}:/out",
                    "-v", f"{self.root.as_posix()}/core/USI_DATABASE_PASSWORD:/run/db-password:ro",
                    "-v", f"{self.root.as_posix()}/core:/settings/core:ro", "-v", f"{self.root.as_posix()}/integrations:/settings/integrations:ro",
                    "-v", f"{self.project}_minio_data:/objects:ro"], (HERE / "backup.sh").read_text(encoding="utf-8"))
            files = {path.name: {"size": path.stat().st_size, "hmac": seal(path, passphrase)} for path in sorted(partial.iterdir())}
            write(partial / "manifest.json", json.dumps({"release": self.load()["release"], "files": files}, indent=2) + "\n")
            step("VERIFYING_BACKUP")
            self.verify(partial)
            os.replace(partial, folder / name)
        except BaseException:
            shutil.rmtree(partial, ignore_errors=True)
            raise
        for outdated in sorted(path for path in folder.iterdir() if BACKUP.fullmatch(path.name))[:-KEEP_BACKUPS]:
            shutil.rmtree(outdated)
        LOG.info("%s: backup %s made and restored on trial", self.project, name)
        return name

    def recovery_options(self, folder):
        return ["-v", f"{folder.as_posix()}:/backup:ro", "-v", f"{self.root.as_posix()}/recovery/backup.key:/run/recovery.key:ro"]

    def verify(self, folder):
        self.container(self.recovery_options(folder), (HERE / "verify-backup.sh").read_text(encoding="utf-8"), network="none")

    def restore(self, name):
        if not BACKUP.fullmatch(name) or not (self.root / "backups" / name).is_dir():
            raise Failed("BACKUP_MISSING")
        data = self.current()
        folder = self.root / "backups" / name
        self.check_seals(folder)
        self.verify(folder)
        self.compose("stop", "api-blue", "api-green")
        try:
            self.container([*self.recovery_options(folder), "-v", f"{self.project}_minio_data:/objects",
                            "-v", f"{self.root.as_posix()}/core/USI_DATABASE_PASSWORD:/run/db-password:ro"],
                           (HERE / "restore.sh").read_text(encoding="utf-8"), code="RESTORE_FAILED")
        finally:
            # `up` could recreate the container; the same one must return.
            self.compose("start", "--wait", f"api-{data['active']}", code="VERSION_UNHEALTHY")
        if not wait_until(self.serving, 60):
            raise Failed("VERSION_UNHEALTHY")

    def check_seals(self, folder):
        passphrase = run(["docker", "run", "--rm", "-i", "--network", "none", "--entrypoint", "openssl", *self.recovery_options(folder),
                          self.settings["postgresImage"], "cms", "-decrypt", "-inform", "DER", "-in", "/backup/key.cms",
                          "-inkey", "/run/recovery.key"], "BACKUP_DAMAGED", 60, None, True)
        for file, expected in json.loads((folder / "manifest.json").read_text(encoding="utf-8"))["files"].items():
            if Path(file).name != file or not hmac.compare_digest(seal(folder / file, passphrase), expected["hmac"]):
                raise Failed("BACKUP_DAMAGED")

    def apply_ai_limit(self, cents):
        """DEC-AI-LIMIT-001: the company's own installation enforces the limit chosen in the owner's console."""
        if cents is not None and self.ai_limit is not None and cents != self.ai_limit:
            self.request(self.load()["active"], "/api/v1/provisioning/ai-limit", {"limitCents": cents})
            LOG.info("%s: AI limit is now %s cents a month", self.project, cents)

    def apply_mail(self, server):
        """DEC-SHARED-MAIL-001: the owner's mail server for a company without its own. Never logged: it holds a password."""
        if server and self.provided_mail is not None and server["version"] != self.provided_mail:
            self.request(self.load()["active"], "/api/v1/provisioning/mail", server)
            LOG.info("%s: provided mail server is now %s", self.project, server["version"])

    def observe(self):
        data = self.load()
        if not data or not data["running"]:
            return None
        seen = {"slug": self.slug, "healthy": False}
        try:
            if self.serving():
                status = self.request(self.load()["active"], "/api/v1/provisioning/status")
                seen.update(healthy=True, activeUsers=status["activeUsers"], connectedProviders=status["connectedProviders"])
                if "aiLimitCents" in status:  # versions before 2026.12.30-7 do not count AI
                    seen.update(aiCostMicroUsd=status["aiCostMicroUsd"])
                    self.ai_limit = status["aiLimitCents"]
                if "providedMail" in status:  # versions before 2026.12.30-12 only have their own mail
                    seen.update(providedMail=status["providedMail"])
                    self.provided_mail = status["providedMail"]
        except (Failed, ValueError, KeyError):
            pass
        return seen


def seal(path, passphrase):
    digest = hmac.new(bytes.fromhex(passphrase), digestmod=hashlib.sha256)
    with path.open("rb") as source:
        while chunk := source.read(1 << 20):
            digest.update(chunk)
    return digest.hexdigest()


def run(command, code, timeout, stdin=None, capture=False, check=True):
    try:
        done = subprocess.run(command, input=(stdin or "").encode(), timeout=timeout,  # bytes: Windows would change line ends
                              stdout=subprocess.PIPE if capture else subprocess.DEVNULL, stderr=subprocess.PIPE,
                              creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    except (subprocess.TimeoutExpired, OSError) as error:
        LOG.error("%s: %s", " ".join(command[:3]), type(error).__name__)
        raise Failed(code) from error
    if check and done.returncode != 0:
        LOG.error("%s ... ended with %s: %s", " ".join(command[:5]), done.returncode, done.stderr.decode("utf-8", "replace").strip()[-2000:])
        raise Failed(code)
    return done.stdout.decode("utf-8", "replace").replace("\r\n", "\n") if capture else done.returncode


def wait_until(condition, seconds):
    until = time.monotonic() + seconds
    while not condition():
        if time.monotonic() > until:
            return False
        time.sleep(1)
    return True


def image_names(releases, version):
    release = next((entry for entry in releases if entry["version"] == version), None)
    if release is None:
        raise Failed("VERSION_MISSING")
    for image in (release["api"], release["web"]):
        run(["docker", "image", "inspect", image], "VERSION_MISSING", 30)
    return {"api": release["api"], "web": release["web"]}


class Agent:
    def __init__(self, state, console=None, token=None):
        self.state = state
        self.console = console
        self.token = token
        self.job = None
        self.lock = threading.Lock()
        (state / "environments").mkdir(parents=True, exist_ok=True)

    def settings(self):
        path = self.state / "settings.json"
        return {**DEFAULTS, **(json.loads(path.read_text(encoding="utf-8")) if path.exists() else {})}

    def releases(self):
        """Newest first; written by build_release.py."""
        path = self.state / "releases.json"
        entries = json.loads(path.read_text(encoding="utf-8")) if path.exists() else []
        return [entry for entry in entries if RELEASE.fullmatch(entry["version"])]

    def environment(self, slug):
        return Environment(self.state, slug, self.settings())

    def call(self, path, body=None):
        request = urllib.request.Request(self.console + "/api/v1/platform-agent" + path, method="POST",
                                         data=json.dumps(body).encode() if body is not None else b"",
                                         headers={"Authorization": "Bearer " + self.token, "Content-Type": "application/json"})
        with urllib.request.urlopen(request, timeout=20) as response:
            text = response.read()
        return json.loads(text) if text else None

    def beat(self):
        """Runs beside long operations, so the console keeps seeing the agent and the job is not given to another one."""
        while True:
            try:
                environments = [self.environment(folder.name) for folder in sorted((self.state / "environments").iterdir())
                                if SLUG.fullmatch(folder.name)]
                seen = [environment.observe() for environment in environments]
                wanted = self.call("/heartbeat", {"releases": [entry["version"] for entry in self.releases()][:50],
                                                  "environments": [entry for entry in seen if entry]})
                self.report()
                for environment in environments:
                    try:
                        environment.apply_ai_limit(((wanted or {}).get("aiLimits") or {}).get(environment.slug))
                    except Failed as failure:  # tried again with the next heartbeat
                        LOG.warning("%s did not take the AI limit: %s", environment.project, failure.code)
                    try:
                        environment.apply_mail(((wanted or {}).get("mail") or {}).get(environment.slug))
                    except Failed as failure:
                        LOG.warning("%s did not take the mail server: %s", environment.project, failure.code)
            except (OSError, ValueError, KeyError, Failed) as error:
                LOG.warning("The console did not take the heartbeat: %s", type(error).__name__)
            time.sleep(15)

    def report(self, step=None):
        with self.lock:
            if self.job is None:
                return
            if step:
                self.job["step"] = step
                LOG.info("%s %s: %s", self.job["slug"], self.job["kind"], step)
            if self.job.get("step"):
                self.call(f"/jobs/{self.job['jobId']}/progress", {"claimToken": self.job["claimToken"], "step": self.job["step"]})

    def step(self, name):
        try:
            self.report(name)
        except OSError as error:  # an operation in progress is finished even when the console is restarting
            LOG.warning("Progress was not reported: %s", type(error).__name__)

    def carry_out(self, work):
        if not (SLUG.fullmatch(work["slug"]) and URL.fullmatch(work["publicUrl"]) and 1024 <= work["port"] <= 65535):
            raise Failed("INVALID_WORK")
        environment = self.environment(work["slug"])
        kind = work["kind"]
        if kind == "CREATE":
            return environment.create(work, self.releases(), self.step)
        if kind == "START":
            return environment.resume(self.releases(), self.step)
        if kind == "STOP":
            return environment.stop(self.step)
        if kind == "DELETE":
            return environment.delete(self.step)
        if kind in ("UPDATE", "ROLLBACK"):
            return environment.replace(work, self.releases(), self.step)
        if kind == "BACKUP":
            environment.current()
            self.step("BACKING_UP")
            environment.backup(self.step)
            return None
        if kind == "INVITE_ADMIN":
            return environment.invite(work, self.step)
        if kind == "ENTER":
            return environment.enter(work, self.step)
        raise Failed("INVALID_WORK")

    def serve(self):
        threading.Thread(target=self.beat, daemon=True).start()
        LOG.info("Agent started")
        while True:
            try:
                work = self.call("/jobs/claim")
            except (OSError, ValueError) as error:
                LOG.warning("The console is unavailable: %s", type(error).__name__)
                time.sleep(5)
                continue
            if work is None:
                time.sleep(2)
                continue
            self.handle(work)

    def handle(self, work):
        with self.lock:
            self.job = work
        LOG.info("%s %s started", work["slug"], work["kind"])
        result = {"claimToken": work["claimToken"], "succeeded": True}
        try:
            result.update(self.carry_out(work) or {})
            LOG.info("%s %s done", work["slug"], work["kind"])
        except Failed as failure:
            LOG.error("%s %s failed: %s", work["slug"], work["kind"], failure.code)
            result.update(succeeded=False, errorCode=failure.code)
        except Exception:
            LOG.exception("%s %s failed", work["slug"], work["kind"])
            result.update(succeeded=False, errorCode="AGENT_FAILURE")
        with self.lock:
            self.job = None
        for attempt in range(60):
            try:
                self.call(f"/jobs/{work['jobId']}/finish", result)
                return
            except urllib.error.HTTPError as error:
                LOG.error("The console refused the result: %s", error.code)
                if error.code < 500:
                    return
            except OSError:
                pass
            time.sleep(5)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--state", type=Path, required=True)
    parser.add_argument("--console", default="http://127.0.0.1:8080")
    parser.add_argument("--token-file", type=Path)
    commands = parser.add_subparsers(dest="command")
    restore = commands.add_parser("restore")
    restore.add_argument("slug")
    restore.add_argument("backup")
    arguments = parser.parse_args()
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
    state = arguments.state.resolve()
    if arguments.command == "restore":
        Agent(state).environment(arguments.slug).restore(arguments.backup)
        LOG.info("Restored")
        return
    if arguments.token_file is None:
        parser.error("--token-file is required")
    token = arguments.token_file.read_text(encoding="utf-8").strip()
    if len(token) < 32:
        parser.error("The token must have at least 32 characters")
    Agent(state, arguments.console.rstrip("/"), token).serve()


if __name__ == "__main__":
    main()
