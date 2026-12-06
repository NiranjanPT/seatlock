# One recipe for all five Spring Boot services. The build context is the repository root (a multi-module Maven build
# needs the parent POM and `common`); the module and its port are build arguments:
#
#   docker build -f docker/spring-service.Dockerfile --build-arg MODULE=booking-service --build-arg PORT=8083 \
#     -t seatlock/booking-service:local .
#
# `make images` (docker-compose.app.yml) builds all five this way, plus the frontend.
#
# Tests do NOT run in this build: CI runs `./mvnw verify` (unit + Testcontainers ITs) as its own pipeline stage (P13)
# before any image is built. An image build that ran them would need Docker inside Docker for Testcontainers and would
# repeat minutes of tests for every image.

# Base images pinned to an exact patch release (never :latest), so every build gets the same JDK/JRE.
ARG JDK_IMAGE=eclipse-temurin:25.0.5.1_2-jdk-resolute
ARG JRE_IMAGE=eclipse-temurin:25.0.5.1_2-jre-resolute

# ------------------------------------------------------------------------------------------------ 1. build the jar
FROM ${JDK_IMAGE} AS build
ARG MODULE

# The Maven wrapper downloads its Maven .zip and checks it against the SHA-256 in maven-wrapper.properties; without
# `unzip` it would switch to the .tar.gz, whose checksum differs. Build stage only: nothing of this reaches the image.
RUN apt-get update \
 && apt-get install -y --no-install-recommends unzip \
 && rm -rf /var/lib/apt/lists/*

WORKDIR /src

# Layer order = cache order. POMs change rarely, sources often: copying them first means a code change never
# invalidates these layers. The reactor needs every module's POM (the parent lists them all), even though only
# `common` and the one module are built.
COPY mvnw ./
COPY .mvn/ .mvn/
COPY pom.xml ./
COPY common/pom.xml common/
COPY gateway/pom.xml gateway/
COPY auth-service/pom.xml auth-service/
COPY catalog-service/pom.xml catalog-service/
COPY booking-service/pom.xml booking-service/
COPY notification-service/pom.xml notification-service/
COPY common/src/main/ common/src/main/
COPY ${MODULE}/src/main/ ${MODULE}/src/main/

# The local Maven repository (~/.m2: dependencies and the wrapper's Maven itself) lives in a BuildKit cache mount, not
# in a layer: it survives every rebuild, so a rebuild never downloads a dependency again, and it is never shipped.
# One shared id for all five services; sharing=locked lets only one build write it at a time (Maven's local repository
# is not safe for concurrent writers). -Dmaven.test.skip: tests are neither compiled nor run (see the top).
RUN --mount=type=cache,id=seatlock-m2,target=/root/.m2,sharing=locked \
    ./mvnw -B -pl "${MODULE}" -am package -Dmaven.test.skip=true \
 && cp "${MODULE}/target/${MODULE}-"*.jar /app.jar

# ------------------------------------------------------------------------------------------------ 2. split into layers
FROM ${JDK_IMAGE} AS layers
WORKDIR /x
COPY --from=build /app.jar /app.jar
# Spring Boot's layered jar: dependencies / spring-boot-loader / snapshot-dependencies / application, from the rarest
# change to the most frequent. --launcher keeps Boot's launcher, so the classpath order stays exactly as in the jar.
# Then every timestamp is set to 1970: extracted files would otherwise get the extraction time, and an unchanged
# dependency layer would get a new digest on every build (no reuse on pull/push).
RUN java -Djarmode=tools -jar /app.jar extract --layers --launcher --destination /x \
 && find /x -exec touch -h -d @0 {} +

# ------------------------------------------------------------------------------------------------ 3. runtime image
FROM ${JRE_IMAGE}
ARG PORT

# A fixed, numeric non-root user: Kubernetes (runAsNonRoot) can only verify a numeric USER. The application files
# below stay owned by root and read-only for it, so a compromised process cannot rewrite its own code.
RUN groupadd --system --gid 10001 spring \
 && useradd --system --uid 10001 --gid spring --no-create-home --home-dir /nonexistent --shell /usr/sbin/nologin spring

COPY --chmod=755 docker/healthcheck.sh /usr/local/bin/healthcheck

# Least to most frequently changed, `application` (our own classes) last: a code change rebuilds only that ~1 MB
# layer. Every layer after a changed one is rebuilt too (and gets a new digest), so nothing may come after it.
WORKDIR /app
COPY --from=layers /x/dependencies/ ./
COPY --from=layers /x/spring-boot-loader/ ./
COPY --from=layers /x/snapshot-dependencies/ ./
COPY --from=layers /x/application/ ./

# - SERVER_PORT: the port Spring listens on (same value as its application.yml) and the one the healthcheck asks.
# - LOG_FORMAT=json: one JSON object per log line for log shippers (common/seatlock-logging-json.yml).
# - JAVA_OPTS, the JVM flags (overridable per container):
#   - heap = 50 % of the container's memory limit. Measured in P12: non-heap memory (metaspace ~145 MB in catalog and
#     booking, code cache, threads, direct buffers) is 100-185 MB per service, so a heap allowed to grow to 60 % could
#     push a container past its limit (OOM kill) under load;
#   - exit on OutOfMemoryError, so the container restarts (restart policy / Kubernetes) instead of limping on;
#   - --enable-native-access: Netty (gateway; Lettuce) loads its native epoll library with System.loadLibrary, which
#     JDK 24+ reports with a 4-line WARNING on stderr unless the code is allowed native access (JEP 472).
#   Not JAVA_TOOL_OPTIONS (or JDK_JAVA_OPTIONS): the JVM announces those on stderr ("Picked up JAVA_TOOL_OPTIONS: ..."),
#   a plain-text first line in an otherwise JSON log. JAVA_TOOL_OPTIONS stays free for ad-hoc debugging.
ENV SERVER_PORT=${PORT} \
    LOG_FORMAT=json \
    JAVA_OPTS="-XX:MaxRAMPercentage=50 -XX:+ExitOnOutOfMemoryError --enable-native-access=ALL-UNNAMED"

USER 10001:10001
EXPOSE ${PORT}

# Docker sends SIGTERM on `docker stop` (the default, stated for clarity). java must be PID 1 to receive it: the shell
# below only expands $JAVA_OPTS and then `exec`s java, which replaces the shell in the same process (PID 1). Spring's
# graceful shutdown (server.shutdown=graceful, 20 s per phase) then finishes in-flight requests first;
# docker-compose.app.yml gives it 30 s before SIGKILL.
STOPSIGNAL SIGTERM

# Healthy = readiness UP (the database for catalog/booking/auth). --start-interval checks every 3 s during the first
# 90 s, so a container that started in 15 s is reported healthy at once instead of after a full 15 s interval.
HEALTHCHECK --start-period=90s --start-interval=3s --interval=15s --timeout=3s --retries=3 \
  CMD ["/usr/local/bin/healthcheck"]

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS org.springframework.boot.loader.launch.JarLauncher"]

# OCI labels last: GIT_SHA changes with every commit, and an ARG used early would invalidate every layer after it.
ARG MODULE
ARG GIT_SHA=unknown
ARG VERSION=unknown
LABEL org.opencontainers.image.title="seatlock-${MODULE}" \
      org.opencontainers.image.source="https://github.com/NiranjanPT/seatlock" \
      org.opencontainers.image.revision="${GIT_SHA}" \
      org.opencontainers.image.version="${VERSION}" \
      org.opencontainers.image.licenses="NONE"
