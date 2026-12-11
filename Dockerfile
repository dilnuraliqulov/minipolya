# syntax=docker/dockerfile:1
#
# MiniPolya backend: Maven on JDK 21 builds the jar, a slim JRE 21 runs it as Spring Boot
# layers. Built by CI (.github/workflows/publish.yml) for linux/amd64 and pushed to
# ghcr.io/dilnuraliqulov/minipolya-backend; the servers only pull. deploy/docker-compose.build.yml
# can still build it on a server by hand, as a fallback.
#
# Build arguments (both optional; a local build says "unknown"):
#   GIT_SHA     the full commit SHA         → GET /api/version "commit", image label
#   BUILD_TIME  ISO-8601 UTC, e.g. 2026-12-08T10:15:30Z → GET /api/version "built"

# ---------------------------------------------------------------------------------------
# Stage 1 — build. The full JDK and Maven exist only here and never reach the server image.
# ---------------------------------------------------------------------------------------
FROM maven:3.9.11-eclipse-temurin-21 AS build

WORKDIR /build

# Dependencies first, in their own layer: pom.xml changes rarely, so a code-only change
# re-uses them. Two caches work together here:
#
#   * the BuildKit cache mount (/root/.m2, id minipolya-m2) survives between builds on the
#     same machine, so a pom.xml change downloads only what is new;
#   * the copy into /opt/m2 is an ordinary LAYER, which is what CI's GitHub Actions cache
#     (cache-to type=gha) can store — cache mounts are not exported, so without this layer
#     every CI build on a fresh runner would download the whole repository again.
#
# The package step reads /opt/m2 as a read-only tail repository (maven.repo.local.tail,
# Maven 3.9+), so it works with a cold cache mount too.
COPY pom.xml ./
RUN --mount=type=cache,id=minipolya-m2,target=/root/.m2 \
    mvn -B -ntp -q dependency:go-offline \
 && mkdir -p /opt/m2 \
 && cp -a /root/.m2/repository /opt/m2/repository

COPY src/main ./src/main

# A .env (or any secret file) must never reach an image. .dockerignore keeps it out of the
# context; this fails the build loudly if that ever stops being true.
RUN if find /build -name '.env*' -print | grep -q .; then \
      echo 'ERROR: a .env file is in the build context — fix .dockerignore' >&2; exit 1; \
    fi

# Tests are not compiled or run here (-Dmaven.test.skip): CI runs the full suite against a
# real PostgreSQL before this image is ever built, and the image is only built from a commit
# that passed it. src/test is not even in the context (.dockerignore).
RUN --mount=type=cache,id=minipolya-m2,target=/root/.m2 \
    mvn -B -ntp -q -Dmaven.test.skip=true \
        -Dmaven.repo.local=/root/.m2/repository \
        -Dmaven.repo.local.tail=/opt/m2/repository \
        package

# Spring Boot's layered jar, extracted: dependencies (rarely change), the loader, snapshot
# dependencies, and the application itself (every change). Each becomes its own image
# layer below, so a code-only release pulls a layer of a few hundred KB, not 100 MB.
RUN java -Djarmode=tools -jar target/minipolya-backend.jar \
        extract --layers --launcher --destination /build/extracted

# ---------------------------------------------------------------------------------------
# Stage 2 — run. JRE only: no compiler, no Maven, no build cache.
# ---------------------------------------------------------------------------------------
FROM eclipse-temurin:21-jre-noble AS runtime

# curl is for the container health check and the auto-update script's version check, and
# nothing else. --no-install-recommends keeps it small; the apt lists go in the same layer.
RUN apt-get update \
 && apt-get install -y --no-install-recommends curl \
 && rm -rf /var/lib/apt/lists/*

# A non-root account owning nothing it does not need. The application files are owned by
# root and only readable: the process cannot rewrite its own code. /app/uploads is the mount
# point for the uploads volume and is the one place it writes.
RUN groupadd --system --gid 10001 minipolya \
 && useradd --system --uid 10001 --gid minipolya --home-dir /app --shell /usr/sbin/nologin minipolya \
 && mkdir -p /app/uploads \
 && chown minipolya:minipolya /app/uploads

WORKDIR /app

# Least to most often changed, one layer each.
COPY --from=build --chown=root:root /build/extracted/dependencies/ ./
COPY --from=build --chown=root:root /build/extracted/spring-boot-loader/ ./
COPY --from=build --chown=root:root /build/extracted/snapshot-dependencies/ ./
COPY --from=build --chown=root:root /build/extracted/application/ ./

USER 10001:10001

# What the JVM may use, expressed against the container's memory limit (set per server in
# deploy/docker-compose.staging.yml / docker-compose.prod.yml), never the host's RAM:
#
#   MaxRAMPercentage=70        the heap tops out at 70% of the limit: ~630 MB of staging's
#                              900 MB, ~1.4 GB of prod's default 2 GB. The rest is metaspace,
#                              thread stacks, code cache and the JVM itself. A percentage,
#                              not -Xmx, so raising the limit is enough.
#   InitialRAMPercentage=30    start with a usable heap instead of growing into it.
#   (no GC flag)               the JVM chooses: SerialGC under ~1.8 GB or on 1 CPU (staging's
#                              900 MB — least memory overhead), G1 on a bigger limit with 2+
#                              CPUs (prod). The right default on both servers.
#   MaxMetaspaceSize=256m      a class-loader leak becomes a clear error rather than the
#                              kernel killing the container.
#   ExitOnOutOfMemoryError     die on OOM rather than limp on with a broken heap, so
#                              `restart: unless-stopped` restarts a working process.
#   HeapDumpOnOutOfMemoryError is deliberately NOT set: a dump would fill the disk and would
#                              contain users' data.
#
# JAVA_OPTS_EXTRA is appended, for a one-off flag from compose without rebuilding.
ENV JAVA_OPTS="-XX:MaxRAMPercentage=70.0 -XX:InitialRAMPercentage=30.0 \
-XX:MaxMetaspaceSize=256m -XX:+ExitOnOutOfMemoryError -Dfile.encoding=UTF-8" \
    JAVA_OPTS_EXTRA=""

EXPOSE 8080

# Is the application actually serving? /actuator/health is the only actuator endpoint
# exposed and answers {"status":"UP"} with no detail, and its DB indicator means a reachable
# database as well. 120 s of start-period covers Liquibase on a cold database.
HEALTHCHECK --interval=30s --timeout=5s --start-period=120s --retries=3 \
  CMD curl -fsS http://127.0.0.1:8080/actuator/health || exit 1

# Build identity, last: it changes on every build, so everything above stays cached.
# The label is what deploy/auto-update.sh compares with GET /api/version.
ARG GIT_SHA=""
ARG BUILD_TIME=""
LABEL org.opencontainers.image.source="https://github.com/dilnuraliqulov/minipolya" \
      org.opencontainers.image.title="minipolya-backend" \
      org.opencontainers.image.revision="${GIT_SHA}" \
      org.opencontainers.image.created="${BUILD_TIME}"
ENV GIT_SHA="${GIT_SHA}" \
    BUILD_TIME="${BUILD_TIME}"

# sh -c so the options are split into words; exec so the JVM is PID 1 and receives SIGTERM
# from `docker compose stop` directly, letting Spring shut down in an orderly way.
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS $JAVA_OPTS_EXTRA org.springframework.boot.loader.launch.JarLauncher"]
