#!/usr/bin/env python3
"""Checks HDInbox once a minute and reports to an outside watcher, which e-mails the owner (docs/STAGING_SERVER.md).

A server that is down cannot send its own warning, so the watcher raises the alarm when the reports stop, too.
The report names only the failed part: no company names, addresses or log lines leave the server.
"""
import argparse
from concurrent.futures import ThreadPoolExecutor
import json
from pathlib import Path
import shutil
import socket
import ssl
import subprocess
import time
import urllib.request

SERVICES = ("api", "web", "caddy", "postgres", "rabbitmq", "minio", "clamav")
UNITS = ("hdinbox-agent.service", "hdinbox-logs.timer")
MINUTES = 3  # a deployment restarts a service for less than this
DISK_PERCENT = 90
CERTIFICATE_DAYS = 10


def command(*arguments):
    done = subprocess.run(arguments, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True, timeout=30)
    return done.stdout


def containers(listing):
    """Services of the main installation that are missing, stopped or unhealthy."""
    states = dict(line.split("\t", 1) for line in listing.splitlines() if "\t" in line)
    return [f"service {name}" for name in SERVICES
            if not states.get(name, "").startswith("Up") or "unhealthy" in states[name]]


def page_opens(url):
    try:
        with urllib.request.urlopen(url + "/login", timeout=15) as answer:
            return answer.status == 200
    except OSError:
        return False


def certificate_days(host):
    try:
        with socket.create_connection((host, 443), timeout=10) as plain, \
                ssl.create_default_context().wrap_socket(plain, server_hostname=host) as secure:
            return (ssl.cert_time_to_seconds(secure.getpeercert()["notAfter"]) - time.time()) / 86400
    except (OSError, ValueError):
        return None  # the page check reports an address that does not answer


def companies(state):
    """Addresses of the companies that should be running."""
    urls = []
    for file in sorted((state / "environments").glob("*/environment.json")):
        data = json.loads(file.read_text(encoding="utf-8"))
        if data.get("running"):
            urls.append(data["url"])
    return urls


def check(host, platform, units=UNITS):
    problems = containers(command("docker", "ps", "-a", "--filter", "label=com.docker.compose.project=usi-staging",
                                  "--format", '{{.Label "com.docker.compose.service"}}\t{{.Status}}'))
    others = companies(platform)
    with ThreadPoolExecutor(8) as pool:
        main, *rest = pool.map(page_opens, [f"https://{host}", *others])
    if not main:
        problems.append("public address")
    silent = rest.count(False)
    if silent:
        problems.append(f"company environments not answering: {silent} of {len(others)}")
    days = certificate_days(host)
    if days is not None and days < CERTIFICATE_DAYS:
        problems.append(f"certificate expires in {int(days)} days")
    disk = shutil.disk_usage("/")
    if disk.used * 100 >= disk.total * DISK_PERCENT:
        problems.append(f"disk {disk.used * 100 // disk.total}% full")
    problems += [unit for unit in units if command("systemctl", "is-active", unit).strip() != "active"]
    return problems


def lasting(problems, file):
    """Problems seen for MINUTES checks in a row; short restarts raise no alarm."""
    before = json.loads(file.read_text(encoding="utf-8")) if file.exists() else {}
    # The numbers in a message change, the problem stays the same.
    counts = {key(problem): before.get(key(problem), 0) + 1 for problem in problems}
    file.write_text(json.dumps(counts), encoding="utf-8")
    return [problem for problem in problems if counts[key(problem)] >= MINUTES]


def key(problem):
    return "".join(character for character in problem if not character.isdigit())


def report(url, problems):
    request = urllib.request.Request(url.rstrip("/") + ("/fail" if problems else ""), ("\n".join(problems) or "OK").encode())
    with urllib.request.urlopen(request, timeout=20):
        pass


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--host-file", type=Path, required=True, help="runtime.env with USI_PUBLIC_HOST")
    parser.add_argument("--platform", type=Path, required=True)
    parser.add_argument("--memory", type=Path, required=True)
    parser.add_argument("--watcher-file", type=Path, required=True, help="the private report address of the watcher")
    arguments = parser.parse_args()
    host = next(line.split("=", 1)[1].strip() for line in arguments.host_file.read_text(encoding="utf-8").splitlines()
                if line.startswith("USI_PUBLIC_HOST="))
    now = check(host, arguments.platform)
    problems = lasting(now, arguments.memory)
    for problem in now:
        print(("ALARM: " if problem in problems else "seen: ") + problem)
    if arguments.watcher_file.exists():
        report(arguments.watcher_file.read_text(encoding="utf-8").strip(), problems)


if __name__ == "__main__":
    main()
