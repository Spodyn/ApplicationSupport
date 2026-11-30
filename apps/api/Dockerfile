# syntax=docker/dockerfile:1
FROM scratch AS maven-cache
COPY infra/maven-cache-empty/.keep /.keep

FROM eclipse-temurin:25-jdk-noble@sha256:8599ea2d8f71696f00dcdf46213a4b65fa97ceeaa318671fccba6b0af2727792 AS build
# The Ubuntu HTTPS mirror serves the same signed Noble pockets.
RUN sed -E -i \
    -e 's#^URIs: http://(archive|security)\.ubuntu\.com/ubuntu/?$#URIs: https://azure.archive.ubuntu.com/ubuntu/#' \
    -e 's#^URIs: http://ports\.ubuntu\.com/#URIs: https://ports.ubuntu.com/#' \
    /etc/apt/sources.list.d/ubuntu.sources \
    && apt-get -o APT::Update::Error-Mode=any update \
    && apt-get install -y --no-install-recommends curl ca-certificates unzip \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /build
COPY apps/api/.mvn .mvn
COPY apps/api/mvnw apps/api/pom.xml ./
RUN chmod +x mvnw
COPY apps/api/src src
ARG USI_MAVEN_OFFLINE=false
# Named context is read-only and contains dependency artifacts, never settings/secrets.
# The default empty stage preserves the ordinary cold/local source build.
RUN --mount=type=cache,id=usi-api-maven,target=/root/.m2,sharing=locked \
    --mount=type=bind,from=maven-cache,target=/opt/usi-maven-cache \
    cp -a /opt/usi-maven-cache/. /root/.m2/ \
    && case "$USI_MAVEN_OFFLINE" in true) set -- --offline ;; false) set -- ;; *) exit 64 ;; esac \
    && ./mvnw --batch-mode "$@" package -Dmaven.test.skip=true

FROM eclipse-temurin:25-jre-noble@sha256:3c6d7b40c2e78d4a8f4fe00af8165c706b34faf672dc21ff0924e583559ec6c2
RUN sed -E -i \
    -e 's#^URIs: http://(archive|security)\.ubuntu\.com/ubuntu/?$#URIs: https://azure.archive.ubuntu.com/ubuntu/#' \
    -e 's#^URIs: http://ports\.ubuntu\.com/#URIs: https://ports.ubuntu.com/#' \
    /etc/apt/sources.list.d/ubuntu.sources \
    && apt-get -o APT::Update::Error-Mode=any update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --gid 10001 usi && useradd --uid 10001 --gid 10001 --no-create-home usi
WORKDIR /opt/usi
COPY --from=build --chown=10001:10001 /build/target/usi-api-0.0.1-SNAPSHOT.jar app.jar
COPY --chmod=755 infra/staging/api-entrypoint.sh /opt/usi/entrypoint.sh
USER 10001:10001
EXPOSE 8080 8081
ENTRYPOINT ["/opt/usi/entrypoint.sh"]
