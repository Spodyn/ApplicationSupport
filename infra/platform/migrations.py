#!/usr/bin/env python3
"""Two versions share one database during an update, so a migration may only add. Refuses changes that break the
version still running. Removing something takes two releases: first stop using it, then remove it in a later release
with the line `-- contract: <release that stopped using it>`.
"""
from pathlib import Path
import re
import sys

# Older migrations were released before updates without a break existed.
FIRST_CHECKED = 84
FORBIDDEN = {
    "drops a table or column": r"\bDROP\s+(TABLE|COLUMN|VIEW|SCHEMA|TYPE)\b",
    "renames something": r"\bRENAME\b",
    "changes a column type": r"\bALTER\s+(COLUMN\s+)?\w+\s+(SET\s+DATA\s+)?TYPE\b",
    "makes a column required": r"\bSET\s+NOT\s+NULL\b",
    "adds a required column without a default": r"\bADD\s+(COLUMN\s+)?(IF\s+NOT\s+EXISTS\s+)?(?!CONSTRAINT\b)\w+\s+(?:(?!\bDEFAULT\b|,|;).)*\bNOT\s+NULL\b(?:(?!\bDEFAULT\b|,|;).)*(?=,|;)",
    "empties a table": r"\bTRUNCATE\b",
}


def problems(sql):
    if re.search(r"(?m)^-- contract: \S+", sql):
        return []
    code = re.sub(r"--[^\n]*|/\*.*?\*/|'(?:[^']|'')*'", " ", sql, flags=re.S)
    return [name for name, pattern in FORBIDDEN.items() if re.search(pattern, code, re.I | re.S)]


def check(folder):
    found = []
    for path in sorted(folder.glob("V*__*.sql")):
        if int(path.name[1:].split("__")[0]) >= FIRST_CHECKED:
            found += [f"{path.name}: {problem}" for problem in problems(path.read_text(encoding="utf-8"))]
    return found


if __name__ == "__main__":
    result = check(Path(__file__).resolve().parents[2] / "apps/api/src/main/resources/db/migration")
    print("\n".join(result) or "Migrations are safe for an update without a break.")
    sys.exit(1 if result else 0)
