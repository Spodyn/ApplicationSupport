"""Prepare a fresh Docker context containing only warmed public build dependencies.

The caller warms the existing Maven repository with the committed wrapper first.
Never copy settings.xml, environment files, credentials or the whole Maven home.
"""
import argparse
from pathlib import Path
import shutil


def prepare(maven_home: Path, output: Path) -> int:
    repository = maven_home / "repository"
    if repository.is_symlink() or not repository.is_dir():
        raise ValueError("A warmed regular Maven repository is required")
    source = repository.resolve()
    destination = output.resolve()
    if destination == source or source in destination.parents or destination in source.parents:
        raise ValueError("Maven context must be separate from the source repository")
    if output.exists() or output.is_symlink():
        raise ValueError("Maven context destination must be fresh")
    files = []
    for path in repository.rglob("*"):
        if path.is_symlink():
            raise ValueError("Maven cache links are not permitted")
        if path.is_file() and path.name != "settings.xml" and not path.name.startswith(".env") and not path.name.endswith(".lastUpdated"):
            files.append(path)
    if not files:
        raise ValueError("A nonempty warmed Maven repository is required")
    output.mkdir(parents=True)
    for path in files:
        target = output / "repository" / path.relative_to(repository)
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(path, target)
    return len(files)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--maven-home", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    count = prepare(args.maven_home, args.output)
    print(f"Prepared dependency-only Maven context: {count} files; no settings or environment files")
