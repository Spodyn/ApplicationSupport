#!/usr/bin/env bash
set -euo pipefail
: "${USI_RELEASE_SHA:?}" "${GITHUB_ACTOR:?}" "${GITHUB_TOKEN:?}"
[[ "$USI_RELEASE_SHA" =~ ^[0-9a-f]{40}$ ]]
printf '%s' "$GITHUB_TOKEN" | docker login ghcr.io -u "$GITHUB_ACTOR" --password-stdin
release=$(mktemp)
trap 'rm -f "$release"' EXIT
printf '{"sha":"%s","images":{' "$USI_RELEASE_SHA" > "$release"
separator=
version=$(python3 -c 'import json; print(json.load(open("package.json"))["version"])')
for name in api web minio mc; do
  context=.
  build_options=()
  case "$name" in
    api)
      file=apps/api/Dockerfile
      if [ -n "${USI_MAVEN_BUILD_CONTEXT:-}" ]; then
        test -d "$USI_MAVEN_BUILD_CONTEXT/repository"
        build_options+=(--build-context "maven-cache=$USI_MAVEN_BUILD_CONTEXT" --build-arg USI_MAVEN_OFFLINE=true)
      fi
      if [ -n "${USI_TDLIB_BUILD_CONTEXT:-}" ]; then
        python3 infra/staging/tdlib_cache.py ensure "$USI_TDLIB_BUILD_CONTEXT"
        build_options+=(--build-context "tdlib=$USI_TDLIB_BUILD_CONTEXT")
      fi
      ;;
    web) file=apps/web/Dockerfile ;;
    minio) file=infra/minio/Dockerfile.server; context=infra/minio ;;
    mc) file=infra/minio/Dockerfile.mc; context=infra/minio ;;
  esac
  image="ghcr.io/spodyn/applicationsupport-$name:$USI_RELEASE_SHA"
  docker build "${build_options[@]}" --label "org.opencontainers.image.revision=$USI_RELEASE_SHA" \
    --label "org.opencontainers.image.version=$version-staging+$USI_RELEASE_SHA" \
    --label org.opencontainers.image.source=https://github.com/Spodyn/ApplicationSupport \
    -f "$file" -t "$image" "$context"
  docker push "$image"
  digest=$(docker inspect --format '{{index .RepoDigests 0}}' "$image")
  printf '%s"%s":"%s"' "$separator" "$name" "$digest" >> "$release"
  separator=,
done
python3 infra/staging/scan_images.py \
  "ghcr.io/spodyn/applicationsupport-api:$USI_RELEASE_SHA" \
  "ghcr.io/spodyn/applicationsupport-web:$USI_RELEASE_SHA"
printf '}}\n' >> "$release"
python3 - "$release" <<'PY'
import json,sys
sys.path.insert(0,'infra/staging')
from deployment_policy import validate_images
with open(sys.argv[1]) as source: release=json.load(source)
validate_images(release['sha'],release)
PY
cp "$release" release.json
