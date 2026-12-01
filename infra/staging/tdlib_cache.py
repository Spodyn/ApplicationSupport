#!/usr/bin/env python3
"""Reuse the compiled, pinned TDLib library between trusted container builds.

The output of the Dockerfile's `tdlib` stage is exported to a directory which a CI cache can keep. The
directory then replaces that stage through a named build context. The cache key covers the complete
compile stages (base image digest, source commit and build flags) and the CPU architecture, so any
change compiles again. A missing, stale or altered directory is rebuilt from source.
"""
from __future__ import annotations

import hashlib
import json
import platform
import re
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
DOCKERFILE = ROOT / "apps/api/Dockerfile"
ARTIFACTS = ("out/libtdjson.so", "out/TDLib-LICENSE")
MANIFEST = "usi-tdlib.json"
SCHEMA = "1"
STAGE = re.compile(r"^FROM\s+\S+(?:\s+AS\s+(?P<name>[\w.-]+))?\s*$", re.IGNORECASE)


def stage_definition(dockerfile: str) -> str:
    """Return the syntax directive and every line of the `tdlib-build` and `tdlib` stages."""
    selected: list[str] = []
    found: set[str] = set()
    inside = False
    for index, line in enumerate(dockerfile.replace("\r\n", "\n").split("\n")):
        match = STAGE.match(line)
        if match:
            name = (match.group("name") or "").lower()
            inside = name in ("tdlib-build", "tdlib")
            if inside:
                found.add(name)
        if inside or (index == 0 and line.startswith("# syntax=")):
            selected.append(line.rstrip())
    if found != {"tdlib-build", "tdlib"}:
        raise ValueError("The Dockerfile must define the tdlib-build and tdlib stages.")
    return "\n".join(selected).strip() + "\n"


def cache_key(dockerfile: str, machine: str) -> str:
    digest = hashlib.sha256(f"{SCHEMA}\n{machine}\n{stage_definition(dockerfile)}".encode("utf-8")).hexdigest()
    return f"usi-tdlib-{machine}-{digest}"


def current_key() -> str:
    return cache_key(DOCKERFILE.read_text(encoding="utf-8"), platform.machine().lower())


def _checksum(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for block in iter(lambda: source.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def _checksums(directory: Path) -> dict[str, str]:
    checksums = {}
    for name in ARTIFACTS:
        artifact = directory / name
        if artifact.is_symlink() or not artifact.is_file() or artifact.stat().st_size == 0:
            raise ValueError(f"TDLib artifact is missing or not a regular file: {name}")
        checksums[name] = _checksum(artifact)
    return checksums


def reusable(directory: Path, key: str) -> bool:
    try:
        manifest = json.loads((directory / MANIFEST).read_text(encoding="utf-8"))
        return manifest == {"key": key, "sha256": _checksums(directory)}
    except (OSError, ValueError):
        return False


def ensure(directory: Path, key: str, build=subprocess.check_call) -> bool:
    """Make `directory` hold the library for `key`. Returns True when it was reused."""
    directory = directory.resolve()
    if directory == ROOT or directory in ROOT.parents or ROOT in directory.parents:
        raise ValueError("The TDLib directory must be outside the repository.")
    if reusable(directory, key):
        return True
    # Remove only the files this tool owns before compiling from source.
    shutil.rmtree(directory / "out", ignore_errors=True)
    (directory / MANIFEST).unlink(missing_ok=True)
    directory.mkdir(parents=True, exist_ok=True)
    build(["docker", "build", "--target", "tdlib", "--output", f"type=local,dest={directory}",
           "-f", str(DOCKERFILE), str(ROOT)])
    manifest = {"key": key, "sha256": _checksums(directory)}
    (directory / MANIFEST).write_text(json.dumps(manifest), encoding="utf-8")
    return False


def main(arguments: list[str]) -> None:
    if arguments == ["key"]:
        print(f"key={current_key()}")
    elif len(arguments) == 2 and arguments[0] == "ensure":
        reused = ensure(Path(arguments[1]), current_key())
        print("TDLib: reused the cached library." if reused else "TDLib: compiled the pinned source.", flush=True)
    else:
        raise SystemExit("usage: tdlib_cache.py key | ensure <directory>")


if __name__ == "__main__":
    main(sys.argv[1:])
