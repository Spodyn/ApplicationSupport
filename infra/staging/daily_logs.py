#!/usr/bin/env python3
"""Copies container logs into one text file per UTC day for all companies (DEC-DAILY-LOGS-001, DEC-LOG-VIEWS-001).

  <directory>/2026-12-30.txt       today and the last week
  <directory>/2026-12-01.txt.gz    older days, compressed

Columns: UTC time, company, service, level, person, message. A systemd timer runs it every minute. Each run takes the
closed interval since the previous one, so nothing is written twice and nothing is skipped. Files disappear after 100
days, or earlier, oldest first, when all of them together exceed the size limit. Only the standard library is used.
"""
import argparse
from datetime import date, datetime, timedelta, timezone
import gzip
import json
import os
from pathlib import Path
import re
import shutil
import subprocess

KEEP_DAYS = 100
PLAIN_DAYS = 7
LIMIT_BYTES = 5 * 1024 ** 3
MAIN = "usi-staging"
COMPANY = "usi-env-"
DAY = re.compile(r"(\d{4}-\d{2}-\d{2})\.txt(?:\.gz)?")
LINE = re.compile(r"(\d{4}-\d{2}-\d{2})T(\d{2}:\d{2}:\d{2})(?:\.(\d+))?Z ?(.*)", re.DOTALL)
COLOURS = re.compile(r"\x1b\[[0-9;]*[A-Za-z]")
# Routine lines that say nothing about a problem and would fill most of the file.
NOISE = re.compile(
    r"Failed to publish metrics to OTLP receiver|WebSocketSession\[\d+ current|SelfCheck: Database status OK"
    r"|LOG:  checkpoint (?:starting|complete)|LOG:  restartpoint (?:starting|complete)")
# PostgreSQL repeats the offending values here; the error itself is on the line above.
VALUES = re.compile(r"\b(?:DETAIL|CONTEXT):  ")
POSTGRES = re.compile(r"^\S+ \S+ UTC \[\d+\] (?:\S+ )?(LOG|WARNING|ERROR|FATAL|PANIC|STATEMENT|HINT|NOTICE):  ")
LEVEL_NAMES = {"LOG": "INFO", "STATEMENT": "ERROR", "FATAL": "ERROR", "PANIC": "ERROR", "WARNING": "WARN", "NOTICE": "INFO", "HINT": "INFO"}


def docker(*arguments):
    """Both output streams of a container, because programs log to either."""
    done = subprocess.run(["docker", *arguments], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=300)
    if done.returncode != 0:
        raise RuntimeError(f"docker {arguments[0]} ended with {done.returncode}")
    return done.stdout.decode("utf-8", "replace")


def containers(main_name):
    template = '{{.ID}}\t{{.Label "com.docker.compose.project"}}\t{{.Label "com.docker.compose.service"}}'
    for line in docker("ps", "--all", "--no-trunc", "--format", template).splitlines():
        identifier, project, service = line.split("\t")
        if project == MAIN:
            yield identifier, main_name, service
        elif project.startswith(COMPANY):
            yield identifier, project.removeprefix(COMPANY), service


def readable(message):
    """(level, person, text) of one line; structured lines keep only what helps to find a problem."""
    try:
        fields = json.loads(message) if message.startswith("{") else None
    except ValueError:
        fields = None
    if not isinstance(fields, dict):
        found = POSTGRES.match(message)
        if not found:
            return "", "", message
        level = LEVEL_NAMES.get(found[1], found[1])
        text = message[found.end():]
        return level, "", f"{found[1].lower()}: {text}" if found[1] in ("STATEMENT", "HINT") else text
    level = str(fields.get("level", "")).upper()
    text = str(fields.get("message", fields.get("msg", "")))
    logger = str(fields.get("logger_name", fields.get("logger", ""))).rsplit(".", 1)[-1]
    parts = [f"{logger}: {text}" if logger else text]
    request = fields.get("request")
    if isinstance(request, dict):
        # The query of an address may hold a one-time value, so only the path is kept.
        parts.append(f"{request.get('method', '')} {request.get('host', '')}{str(request.get('uri', '')).split('?')[0]}")
    for name in ("status", "identifier"):
        if fields.get(name):
            parts.append(f"{name}={fields[name]}")
    problem = fields.get("problem")
    if isinstance(problem, dict) and problem.get("detail"):
        parts.append(str(problem["detail"]))
    if isinstance(fields.get("error"), str):
        parts.append(fields["error"])
    if fields.get("correlationId"):
        parts.append(f"[{fields['correlationId']}]")
    if fields.get("stack_trace"):
        parts.append("\n" + str(fields["stack_trace"]).rstrip())
    return level, str(fields.get("user", "")), "  ".join(parts)


def entries(text, company, service):
    """(day, sortable time, time to print, rest of the line); Docker prefixes every line with its UTC time."""
    for raw in text.split("\n"):
        found = LINE.fullmatch(raw.rstrip("\r"))
        if not found:
            continue
        day, clock, fraction, message = found.groups()
        message = COLOURS.sub("", message).rstrip()
        if not message or NOISE.search(message) or VALUES.search(message):
            continue
        fraction = (fraction or "").ljust(9, "0")
        level, person, body = readable(message)
        # One entry stays recognisable: every further line of it is indented.
        body = body.replace("\r", "").replace("\n", "\n    ")
        yield (day, f"{day}T{clock}.{fraction}", f"{day} {clock}.{fraction[:3]} UTC",
               f"{company:<12} {service:<9} {level or '-':<5} {person or '-'}  {body}")


def merged(found):
    """Lines in time order; the same line several times in a row is written once with a count."""
    lines, previous, count = [], None, 0
    for _, moment, body in [*sorted(found, key=lambda entry: entry[0]), (None, None, None)]:
        if body is not None and body == previous:
            count += 1
            continue
        if count > 1:
            lines[-1] = lines[-1].rstrip("\n") + f"  (x{count})\n"
        if body is not None:
            lines.append(f"{moment}  {body}\n")
        previous, count = body, 1
    return lines


def append(path, lines):
    with open(os.open(path, os.O_WRONLY | os.O_CREAT | os.O_APPEND, 0o600), "a", encoding="utf-8", newline="\n") as target:
        target.writelines(lines)


def collect(directory, now, main_name="main"):
    directory.mkdir(mode=0o700, parents=True, exist_ok=True)
    cursor_file = directory / ".cursor.json"
    cursors = json.loads(cursor_file.read_text(encoding="utf-8")) if cursor_file.exists() else {}
    # Lines of the current second may still be arriving; the next run takes them.
    until = now.replace(microsecond=0) - timedelta(seconds=1)
    mark = until.strftime("%Y-%m-%dT%H:%M:%SZ")
    last = mark.removesuffix("Z") + ".000000000"
    collected, following = {}, {}
    for identifier, company, service in containers(main_name):
        since = cursors.get(identifier)
        text = docker("logs", "--timestamps", *(["--since", since] if since else []), "--until", mark, identifier)
        first = since.removesuffix("Z") + ".000000000" if since else ""
        for day, moment, shown, body in entries(text, company, service):
            if first <= moment < last:
                collected.setdefault(day, []).append((moment, shown, body))
        following[identifier] = mark
    for day, found in collected.items():
        append(directory / f"{day}.txt", merged(found))
    temporary = cursor_file.with_suffix(".new")
    temporary.write_text(json.dumps(following), encoding="utf-8")
    os.replace(temporary, cursor_file)


def daily_files(directory):
    """Only files this program names, also those of the former company folders; anything else in the folder stays."""
    for path in [*directory.glob("*.txt*"), *directory.glob("*/*.txt*")]:
        found = DAY.fullmatch(path.name)
        if found and path.is_file():
            yield date.fromisoformat(found[1]), path


def compress(directory, today):
    for day, path in list(daily_files(directory)):
        if path.suffix == ".gz" or day >= today - timedelta(days=PLAIN_DAYS):
            continue
        packed = path.with_name(path.name + ".gz")
        temporary = packed.with_name(packed.name + ".new")
        with open(os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), "wb") as target:
            if packed.exists():
                # Late lines of a day that was already packed: gzip files may be joined.
                target.write(packed.read_bytes())
            with open(path, "rb") as source, gzip.GzipFile(filename=path.name, fileobj=target, mode="wb") as writer:
                shutil.copyfileobj(source, writer)
        os.replace(temporary, packed)
        path.unlink()


def expire(directory, today, limit=LIMIT_BYTES):
    left = []
    for day, path in daily_files(directory):
        if day < today - timedelta(days=KEEP_DAYS):
            path.unlink()
        else:
            left.append((day, path, path.stat().st_size))
    total = sum(size for _, _, size in left)
    for day, path, size in sorted(left, key=lambda entry: entry[0]):
        if total <= limit or day >= today:
            break
        path.unlink()
        total -= size


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--directory", type=Path, required=True)
    parser.add_argument("--name", default="main", help="company name shown for the main installation")
    options = parser.parse_args()
    now = datetime.now(timezone.utc)
    collect(options.directory, now, options.name)
    compress(options.directory, now.date())
    expire(options.directory, now.date())


if __name__ == "__main__":
    main()
