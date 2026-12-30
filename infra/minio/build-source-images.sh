#!/usr/bin/env bash
set -euo pipefail

usi_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
mode="${1:-all}"

# Raise when only the Go toolchain, libraries or runtime packages change.
USI_BUILD="usi1"
MINIO_TAG="RELEASE.2025-10-15T17-29-55Z"
MINIO_COMMIT="9e49d5e7a648f00e26f2246f4dc28e6b07f8c84a"
MC_TAG="RELEASE.2025-08-13T08-35-41Z"
MC_COMMIT="7394ce0dd2a80935aded936b09fa12cbb3cb8096"

build_server() {
  docker build \
    --file "${usi_dir}/Dockerfile.server" \
    --build-arg "MINIO_TAG=${MINIO_TAG}" \
    --build-arg "MINIO_COMMIT=${MINIO_COMMIT}" \
    --tag "usi/minio:${MINIO_TAG}-${USI_BUILD}" \
    "${usi_dir}"
}

build_mc() {
  docker build \
    --file "${usi_dir}/Dockerfile.mc" \
    --build-arg "MC_TAG=${MC_TAG}" \
    --build-arg "MC_COMMIT=${MC_COMMIT}" \
    --tag "usi/minio-mc:${MC_TAG}-${USI_BUILD}" \
    "${usi_dir}"
}

case "${mode}" in
  all)
    build_server
    build_mc
    ;;
  server)
    build_server
    ;;
  mc)
    build_mc
    ;;
  *)
    echo "Usage: $0 [all|server|mc]" >&2
    exit 2
    ;;
esac
