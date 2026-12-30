# syntax=docker/dockerfile:1
FROM eclipse-temurin:25-jre-noble@sha256:3c6d7b40c2e78d4a8f4fe00af8165c706b34faf672dc21ff0924e583559ec6c2 AS ubuntu-ca

FROM node:22.23.2-bookworm-slim@sha256:48e4b67d85f87bd551df43704e24d252f56cc5f8e9718841aace50f19948f0f9 AS build
WORKDIR /app
RUN npm install --global pnpm@11.18.0
COPY package.json pnpm-lock.yaml pnpm-workspace.yaml ./
COPY apps/web/package.json apps/web/package.json
RUN --mount=type=cache,target=/root/.local/share/pnpm/store pnpm install --frozen-lockfile
COPY apps/web apps/web
COPY packages packages
ENV NEXT_PUBLIC_API_BASE_URL=/api/v1 NEXT_PUBLIC_WS_BASE_URL=/ws NEXT_TELEMETRY_DISABLED=1
RUN pnpm --filter @usi/web build

FROM ubuntu:24.04@sha256:73b999393d07f2bf65a40373778a44dc9a6d54ad7718d29247d8ff9413c4d6a8
# A new value fetches the current security fixes instead of the cached layer.
ARG USI_PACKAGES_AS_OF=base
# The minimal Ubuntu image has no CA bundle until this signed install completes.
RUN --mount=type=bind,from=ubuntu-ca,source=/etc/ssl/certs/ca-certificates.crt,target=/tmp/ubuntu-archive-ca.crt \
    sed -E -i \
    -e 's#^URIs: http://(archive|security)\.ubuntu\.com/ubuntu/?$#URIs: https://azure.archive.ubuntu.com/ubuntu/#' \
    -e 's#^URIs: http://ports\.ubuntu\.com/#URIs: https://ports.ubuntu.com/#' \
    /etc/apt/sources.list.d/ubuntu.sources \
    && apt-get -o Acquire::https::CaInfo=/tmp/ubuntu-archive-ca.crt -o APT::Update::Error-Mode=any update \
    && echo "System packages as of ${USI_PACKAGES_AS_OF}" \
    && apt-get -o Acquire::https::CaInfo=/tmp/ubuntu-archive-ca.crt upgrade -y --no-install-recommends \
    && apt-get install -o Acquire::https::CaInfo=/tmp/ubuntu-archive-ca.crt -y --no-install-recommends ca-certificates libstdc++6 \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --gid 10001 node && useradd --uid 10001 --gid 10001 --no-create-home node
COPY --from=build /usr/local/bin/node /usr/local/bin/node
COPY --from=build /usr/local/LICENSE /usr/share/doc/node/LICENSE
ENV NODE_ENV=production HOSTNAME=0.0.0.0 PORT=3000 NEXT_TELEMETRY_DISABLED=1
WORKDIR /app
COPY --from=build --chown=node:node /app/apps/web/.next/standalone ./
COPY --from=build --chown=node:node /app/apps/web/.next/static ./apps/web/.next/static
COPY --from=build --chown=node:node /app/apps/web/public ./apps/web/public
USER node
EXPOSE 3000
CMD ["node", "apps/web/server.js"]
