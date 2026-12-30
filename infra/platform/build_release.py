#!/usr/bin/env python3
"""Builds the images of one version and offers it to the environments. Nothing is updated until the owner asks for it.

  build_release.py --state DIR --version 2026.12.25 [--api-base IMAGE --jar FILE]

  build_release.py --state DIR --version 2026.12.25 --api-image IMAGE --web-image IMAGE

With --api-image and --web-image it offers images that were already built from this source, after the same checks.
With --api-base the API image is the given earlier image with a freshly built jar, which avoids compiling TDLib again.
"""
import argparse
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile

import migrations
from agent import RELEASE, write

ROOT = Path(__file__).resolve().parents[2]
TRIVY = "aquasec/trivy:0.76.2@sha256:8f6bb947dbc528902e11f2f5be52f7b519f6a39d5d148f41166f2040499768fb"


def build(*arguments):
    subprocess.run(["docker", "build", *arguments], check=True)


def vulnerabilities(report):
    """Serious known holes that already have a fix; the image must be rebuilt with it before anyone uses it."""
    return sorted({f"{hole['VulnerabilityID']} {hole['PkgName']} {hole['InstalledVersion']} (fixed in {hole['FixedVersion']})"
                   for result in report.get("Results", []) for hole in result.get("Vulnerabilities") or []
                   if hole.get("FixedVersion") and hole["Severity"] in ("HIGH", "CRITICAL")})


def scan(image, cache):
    with tempfile.TemporaryDirectory() as folder:
        subprocess.run(["docker", "save", image, "-o", str(Path(folder) / "image.tar")], check=True)
        done = subprocess.run(["docker", "run", "--rm", "-v", f"{Path(folder).as_posix()}:/scan:ro", "-v", f"{cache}:/cache", TRIVY,
                               "image", "--quiet", "--timeout", "20m", "--cache-dir", "/cache", "--scanners", "vuln", "--severity", "HIGH,CRITICAL",
                               "--ignore-unfixed", "--format", "json", "--input", "/scan/image.tar"],
                              check=True, stdout=subprocess.PIPE)
    return vulnerabilities(json.loads(done.stdout))


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--state", type=Path, required=True)
    parser.add_argument("--version", required=True)
    parser.add_argument("--api-base")
    parser.add_argument("--jar", type=Path)
    parser.add_argument("--api-image")
    parser.add_argument("--web-image")
    arguments = parser.parse_args()
    if not RELEASE.fullmatch(arguments.version):
        parser.error("A version may contain letters, digits, dots, hyphens and underscores")
    if bool(arguments.api_image) != bool(arguments.web_image):
        parser.error("Give both images or none")
    listing = arguments.state / "releases.json"
    releases = json.loads(listing.read_text(encoding="utf-8")) if listing.exists() else []
    if any(entry["version"] == arguments.version for entry in releases):
        parser.error("This version exists; a released version never changes")
    unsafe = migrations.check(ROOT / "apps/api/src/main/resources/db/migration")
    if unsafe:
        sys.exit("The database change would interrupt people:\n" + "\n".join(unsafe))
    tag = re.sub(r"[^a-z0-9._-]", "-", arguments.version.lower())
    api, web = f"usi-release-api:{tag}", f"usi-release-web:{tag}"
    as_of = datetime.now(timezone.utc).date().isoformat()
    label = ["--label", f"org.opencontainers.image.version={arguments.version}", "--build-arg", f"USI_PACKAGES_AS_OF={as_of}"]

    def build_api():
        if not arguments.api_base:
            return build(*label, "-f", str(ROOT / "apps/api/Dockerfile"), "-t", api, str(ROOT))
        with tempfile.TemporaryDirectory() as context:
            shutil.copyfile(arguments.jar, Path(context) / "app.jar")
            shutil.copyfile(ROOT / "infra/telegram/tdlib_bridge.py", Path(context) / "tdlib_bridge.py")
            entrypoint = (ROOT / "infra/staging/api-entrypoint.sh").read_text(encoding="utf-8")
            (Path(context) / "entrypoint.sh").write_text(entrypoint, encoding="utf-8", newline="\n")
            (Path(context) / "Dockerfile").write_text(
                f"FROM {arguments.api_base}\nARG USI_PACKAGES_AS_OF\nUSER root\n"
                "RUN echo \"System packages as of ${USI_PACKAGES_AS_OF}\" && apt-get -o APT::Update::Error-Mode=any update "
                "&& apt-get upgrade -y --no-install-recommends && rm -rf /var/lib/apt/lists/*\nUSER 10001:10001\n"
                "COPY --chown=10001:10001 app.jar /opt/usi/app.jar\n"
                "COPY --chmod=644 tdlib_bridge.py /opt/usi/tdlib_bridge.py\nCOPY --chmod=755 entrypoint.sh /opt/usi/entrypoint.sh\n",
                encoding="utf-8")
            build(*label, "-t", api, context)

    with ThreadPoolExecutor() as pool:
        if arguments.api_image:
            # Own names: removing or rebuilding the source tag never changes a released version.
            for source, image in ((arguments.api_image, api), (arguments.web_image, web)):
                subprocess.run(["docker", "tag", source, image], check=True)
        else:
            for done in [pool.submit(build_api), pool.submit(build, *label, "-f", str(ROOT / "apps/web/Dockerfile"), "-t", web, str(ROOT))]:
                done.result()
        # Separate caches: two scanners cannot share one.
        found = [hole for holes in pool.map(scan, (api, web), ("usi-trivy-api", "usi-trivy-web")) for hole in holes]
    if found:
        sys.exit("Not offered to anyone, known vulnerabilities have fixes:\n" + "\n".join(found))
    write(listing, json.dumps([{"version": arguments.version, "api": api, "web": web}, *releases], indent=2) + "\n")
    print(f"Version {arguments.version} is ready to be installed.")


if __name__ == "__main__":
    main()
