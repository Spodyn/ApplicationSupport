#!/usr/bin/env python3
"""Copies container logs into one text file per UTC day and deletes files after 100 days (DEC-DAILY-LOGS-001).

  <directory>/2026-12-30.txt          the main installation
  <directory>/<company>/2026-12-30.txt   one company's environment

A systemd timer runs it every minute. Each run takes the closed interval since the previous one, so nothing is written
twice and nothing is skipped. Only the standard library is used.
"""
import argparse
from datetime import date, datetime, timedelta, timezone
import json
import os
from pathlib import Path
import re
import subprocess

KEEP_DAYS = 100
MAIN = "usi-staging"
COMPANY = "usi-env-"
DAY = re.compile(r"(\d{4}-\d{2}-\d{2})\.txt")
LINE = re.compile(r"(\d{4}-\d{2}-\d{2})T(\d{2}:\d{2}:\d{2})(?:\.(\d+))?Z ?(.*)", re.DOTALL)
COLOURS = re.compile(r"\x1b\[[0-9;]*[A-Za-z]")


def docker(*arguments):
    """Both output streams of a container, because programs log to either."""
    done = subprocess.run(["docker", *arguments], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=300)
    if done.returncode != 0:
        raise RuntimeError(f"docker {arguments[0]} ended with {done.returncode}")
    return done.stdout.decode("utf-8", "replace")


def containers():
    template = '{{.ID}}\t{{.Label "com.docker.compose.project"}}\t{{.Label "com.docker.compose.service"}}'
    for line in docker("ps", "--all", "--no-trunc", "--format", template).splitlines():
        identifier, project, service = line.split("\t")
        if project == MAIN:
            yield identifier, "", service
        elif project.startswith(COMPANY):
            yield identifier, project.removeprefix(COMPANY), service


def entries(text, service):
    """(day, sortable time, printable line) for every line; Docker prefixes each one with its UTC time."""
    for raw in text.split("\n"):
        found = LINE.fullmatch(raw.rstrip("\r"))
        if found:
            day, clock, fraction, message = found.groups()
            fraction = (fraction or "").ljust(9, "0")
            message = COLOURS.sub("", message)
            yield day, f"{day}T{clock}.{fraction}", f"{day} {clock}.{fraction[:3]} UTC  {service:<9} {message}\n"


def append(path, lines):
    path.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
    with open(os.open(path, os.O_WRONLY | os.O_CREAT | os.O_APPEND, 0o600), "a", encoding="utf-8", newline="\n") as target:
        target.writelines(lines)


def collect(directory, now):
    directory.mkdir(mode=0o700, parents=True, exist_ok=True)
    cursor_file = directory / ".cursor.json"
    cursors = json.loads(cursor_file.read_text(encoding="utf-8")) if cursor_file.exists() else {}
    # Lines of the current second may still be arriving; the next run takes them.
    until = now.replace(microsecond=0) - timedelta(seconds=1)
    mark = until.strftime("%Y-%m-%dT%H:%M:%SZ")
    last = mark.removesuffix("Z") + ".000000000"
    collected, following = {}, {}
    for identifier, company, service in containers():
        since = cursors.get(identifier)
        text = docker("logs", "--timestamps", *(["--since", since] if since else []), "--until", mark, identifier)
        first = since.removesuffix("Z") + ".000000000" if since else ""
        for day, moment, line in entries(text, service):
            if first <= moment < last:
                collected.setdefault((company, day), []).append((moment, line))
        following[identifier] = mark
    for (company, day), found in collected.items():
        found.sort(key=lambda entry: entry[0])
        append(directory / company / f"{day}.txt", [line for _, line in found])
    temporary = cursor_file.with_suffix(".new")
    temporary.write_text(json.dumps(following), encoding="utf-8")
    os.replace(temporary, cursor_file)


def expire(directory, today):
    """Deletes only files this program names; anything else in the folder stays."""
    oldest = today - timedelta(days=KEEP_DAYS)
    for path in [*directory.glob("*.txt"), *directory.glob("*/*.txt")]:
        found = DAY.fullmatch(path.name)
        if found and date.fromisoformat(found[1]) < oldest:
            path.unlink()


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--directory", type=Path, required=True)
    directory = parser.parse_args().directory
    now = datetime.now(timezone.utc)
    expire(directory, now.date())
    collect(directory, now)


if __name__ == "__main__":
    main()
