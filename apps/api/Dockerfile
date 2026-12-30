# syntax=docker/dockerfile:1
FROM eclipse-temurin:25-jdk-noble@sha256:8599ea2d8f71696f00dcdf46213a4b65fa97ceeaa318671fccba6b0af2727792 AS tdlib-build
RUN sed -E -i \
    -e 's#^URIs: http://(archive|security)\.ubuntu\.com/ubuntu/?$#URIs: https://azure.archive.ubuntu.com/ubuntu/#' \
    -e 's#^URIs: http://ports\.ubuntu\.com/#URIs: https://ports.ubuntu.com/#' \
    /etc/apt/sources.list.d/ubuntu.sources \
    && apt-get -o APT::Update::Error-Mode=any update \
    && apt-get install -y --no-install-recommends git cmake ninja-build clang gperf libssl-dev zlib1g-dev ca-certificates \
    && rm -rf /var/lib/apt/lists/*
RUN git init /src && git -C /src fetch --depth 1 https://github.com/tdlib/td.git b29c8c09a51ca05c7e74b075be5a275c597a0e32 \
    && git -C /src checkout --detach FETCH_HEAD \
    && test "$(git -C /src rev-parse HEAD)" = b29c8c09a51ca05c7e74b075be5a275c597a0e32
RUN cmake -S /src -B /build -G Ninja -DCMAKE_BUILD_TYPE=Release -DCMAKE_C_COMPILER=clang -DCMAKE_CXX_COMPILER=clang++ \
    -DTD_ENABLE_LTO=OFF -DCMAKE_CXX_FLAGS_RELEASE="-O1 -DNDEBUG" \
    && cmake --build /build --target tdjson --parallel 2 \
    && mkdir /out \
    && cp -L /build/libtdjson.so /out/libtdjson.so \
    && cp /src/LICENSE_1_0.txt /out/TDLib-LICENSE

# Only the compiled artifacts. Trusted builds replace this stage with the same output from their cache
# (infra/staging/tdlib_cache.py); without that named context it compiles from the pinned source.
FROM scratch AS tdlib
COPY --from=tdlib-build /out/ /out/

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
# A new value fetches the current security fixes instead of the cached layer.
ARG USI_PACKAGES_AS_OF=base
RUN sed -E -i \
    -e 's#^URIs: http://(archive|security)\.ubuntu\.com/ubuntu/?$#URIs: https://azure.archive.ubuntu.com/ubuntu/#' \
    -e 's#^URIs: http://ports\.ubuntu\.com/#URIs: https://ports.ubuntu.com/#' \
    /etc/apt/sources.list.d/ubuntu.sources \
    && apt-get -o APT::Update::Error-Mode=any update \
    && echo "System packages as of ${USI_PACKAGES_AS_OF}" \
    && apt-get upgrade -y --no-install-recommends \
    && apt-get install -y --no-install-recommends curl python3 libstdc++6 libssl3t64 zlib1g \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --gid 10001 usi && useradd --uid 10001 --gid 10001 --no-create-home usi \
    && install -d -m 0700 -o 10001 -g 10001 /run/usi-telegram
WORKDIR /opt/usi
COPY --from=build --chown=10001:10001 /build/target/usi-api-0.0.1-SNAPSHOT.jar app.jar
COPY --from=tdlib /out/libtdjson.so /out/TDLib-LICENSE /opt/usi/
COPY --chmod=644 infra/telegram/tdlib_bridge.py /opt/usi/tdlib_bridge.py
COPY --chmod=755 infra/staging/api-entrypoint.sh /opt/usi/entrypoint.sh
USER 10001:10001
EXPOSE 8080 8081
ENTRYPOINT ["/opt/usi/entrypoint.sh"]
