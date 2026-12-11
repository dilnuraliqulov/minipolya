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
# An optional seed for the Maven repository: empty here. CI replaces this stage with the
# runner's restored ~/.m2/repository (build-push-action `build-contexts: m2seed=…`, see
# ci.yml / publish.yml), so a build on a fresh runner starts from what the last run already
# downloaded instead of asking Maven Central again — the BuildKit cache mount below is never
# exported to GitHub's cache. A local `docker build` needs nothing: the stage is just empty.
FROM scratch AS m2seed

FROM maven:3.9.11-eclipse-temurin-21 AS build

WORKDIR /build

# Maven Central answers bursts from shared CI addresses with 429 Too Many Requests (and now
# and then a 5xx). Retry those, with backoff, instead of failing the build. MAVEN_ARGS is
# read by every mvn below. Maven 3.9 (resolver 1.x, this image) reads aether.connector.http.*,
# Maven 3.10+ (resolver 2) aether.transport.http.*; each ignores the other's, so both are
# set and a bump of the image keeps the retries. Same values as ci.yml.
ENV MAVEN_ARGS="-B -ntp \
-Daether.connector.http.retryHandler.count=6 \
-Daether.connector.http.retryHandler.interval=10000 \
-Daether.connector.http.retryHandler.intervalMax=120000 \
-Daether.connector.http.retryHandler.serviceUnavailable=429,500,502,503,504 \
-Daether.transport.http.retryHandler.count=6 \
-Daether.transport.http.retryHandler.interval=10000 \
-Daether.transport.http.retryHandler.intervalMax=120000 \
-Daether.transport.http.retryHandler.serviceUnavailable=429,500,502,503,504"

# Dependencies first, in their own layer: pom.xml changes rarely, so a code-only change
# re-uses them. This layer must hold EVERYTHING `package` needs, because the package step
# below runs offline (-o). `dependency:go-offline` alone is not enough: it never resolves
# the compiler's annotationProcessorPaths (lombok, lombok-mapstruct-binding,
# mapstruct-processor), which is exactly what a 429 once broke at package time. So the
# layer also builds a one-class stub with the real pom — the real compiler (processors and
# all), jar and spring-boot repackage — and throws the stub away.
#
# Where the downloads come from, nearest first:
#   * the m2seed stage (CI: the runner's restored ~/.m2/repository), copied in;
#   * the BuildKit cache mount (/root/.m2, id minipolya-m2): survives between builds on the
#     same machine;
#   * Maven Central, with the retries above.
# The result is copied into /opt/m2, an ordinary LAYER that the GitHub Actions layer cache
# (cache-to type=gha in publish.yml) can store; a cache mount is never exported.
COPY pom.xml ./
RUN --mount=type=cache,id=minipolya-m2,target=/root/.m2 \
    --mount=type=bind,from=m2seed,target=/m2seed \
    set -e; \
    mkdir -p /root/.m2/repository; \
    if [ -n "$(ls -A /m2seed 2>/dev/null)" ]; then cp -a /m2seed/. /root/.m2/repository/; fi; \
    mvn -q dependency:go-offline; \
    mkdir -p src/main/java/stub; \
    printf 'package stub;\npublic class Stub { public static void main(String[] a) {} }\n' \
        > src/main/java/stub/Stub.java; \
    mvn -q -Dmaven.test.skip=true package; \
    rm -rf src target; \
    mkdir -p /opt/m2; \
    cp -a /root/.m2/repository /opt/m2/repository

COPY src/main ./src/main

# A .env (or any secret file) must never reach an image. .dockerignore keeps it out of the
# context; this fails the build loudly if that ever stops being true.
RUN if find /build -name '.env*' -print | grep -q .; then \
      echo 'ERROR: a .env file is in the build context — fix .dockerignore' >&2; exit 1; \
    fi

# Tests are not compiled or run here (-Dmaven.test.skip): CI runs the full suite against a
# real PostgreSQL before this image is ever built, and the image is only built from a commit
# that passed it. src/test is not even in the context (.dockerignore).
#
# Offline (-o), from the dependency layer only: no network at this step, so no 429 here.
# If this ever fails with "offline", something the build needs is missing from the layer
# above — fix that step, do not drop -o.
RUN mvn -o -q -Dmaven.test.skip=true \
        -Dmaven.repo.local=/opt/m2/repository \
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
