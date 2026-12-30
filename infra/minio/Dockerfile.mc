# syntax=docker/dockerfile:1

ARG GO_IMAGE=golang:1.26.12-alpine3.25
ARG RUNTIME_IMAGE=alpine:3.25

FROM ${GO_IMAGE} AS build
ARG MC_TAG=RELEASE.2025-08-13T08-35-41Z
ARG MC_COMMIT=7394ce0dd2a80935aded936b09fa12cbb3cb8096

RUN apk add --no-cache bash curl git make perl
WORKDIR /src/mc
RUN git init \
    && git remote add origin https://github.com/minio/mc.git \
    && git fetch --depth=1 origin "refs/tags/${MC_TAG}:refs/tags/${MC_TAG}" \
    && git checkout --detach "${MC_TAG}" \
    && test "$(git rev-parse HEAD)" = "${MC_COMMIT}" \
    && test "$(git describe --tags --exact-match)" = "${MC_TAG}"
# Upstream no longer publishes fixes, so vulnerable libraries are raised here.
RUN go get golang.org/x/crypto@v0.62.0 golang.org/x/net@v0.65.0 golang.org/x/text@v0.45.0 google.golang.org/grpc@v1.86.0 github.com/klauspost/compress@v1.21.0 github.com/prometheus/prometheus@v0.311.3 && go mod tidy
RUN MC_RELEASE=RELEASE make build \
    && ./mc --version | grep -F "${MC_TAG}"

FROM ${RUNTIME_IMAGE}
RUN apk upgrade --no-cache && apk add --no-cache ca-certificates
COPY --from=build /src/mc/mc /usr/bin/mc
COPY --from=build /src/mc/LICENSE /usr/share/licenses/minio-mc/LICENSE
ENTRYPOINT ["/usr/bin/mc"]
