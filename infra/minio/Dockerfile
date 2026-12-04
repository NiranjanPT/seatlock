# MinIO built from source (local dev + Testcontainers only; AWS uses real S3).
#
# Why build it ourselves? Since late 2025 MinIO publishes the community edition as source only: the official
# minio/minio and quay.io/minio/minio images are no longer pullable. We pin the last release tag AND its commit
# SHA, so the build fails loudly if the tag is ever moved.
#
# Built once by docker compose and reused (image: seatlock/minio:2025-10-15).

# ---- build stage --------------------------------------------------------------------------------------------
# MinIO's go.mod needs Go >= 1.24; a newer, still-supported Go gives us a patched standard library.
FROM golang:1.26.11-alpine3.24 AS build

ARG MINIO_TAG=RELEASE.2025-10-15T17-29-55Z
ARG MINIO_COMMIT=9e49d5e7a648f00e26f2246f4dc28e6b07f8c84a
# The release time in RFC 3339; MinIO derives its "RELEASE.<...>" version string from it
ARG MINIO_VERSION=2025-10-15T17:29:55Z

RUN apk add --no-cache git

WORKDIR /src
RUN git clone --depth 1 --branch "${MINIO_TAG}" https://github.com/minio/minio.git . \
 && test "$(git rev-parse HEAD)" = "${MINIO_COMMIT}" \
    || { echo "ERROR: tag ${MINIO_TAG} no longer points to ${MINIO_COMMIT}" >&2; exit 1; }

# Same flags as upstream's Makefile: static binary (CGO off), reproducible paths, version info stamped in
# (MINIO_RELEASE=RELEASE makes it report "RELEASE.<date>" instead of "DEVELOPMENT.<date>").
# The cache mounts keep Go's module and build caches between builds, so a rebuild takes seconds, not minutes.
RUN --mount=type=cache,target=/go/pkg/mod \
    --mount=type=cache,target=/root/.cache/go-build \
    CGO_ENABLED=0 go build -tags kqueue -trimpath \
      -ldflags "$(MINIO_RELEASE=RELEASE go run buildscripts/gen-ldflags.go "${MINIO_VERSION}")" \
      -o /out/minio .

# ---- runtime stage ------------------------------------------------------------------------------------------
FROM alpine:3.24.4

# ca-certificates: MinIO may call out over TLS; busybox wget (already in alpine) is used by the healthcheck
RUN apk add --no-cache ca-certificates \
 && addgroup -S -g 10001 minio \
 && adduser -S -u 10001 -G minio -h /data minio \
 && mkdir -p /data && chown minio:minio /data

COPY --from=build /out/minio /usr/local/bin/minio

# Run as an unprivileged user, never root
USER minio
VOLUME ["/data"]

# 9000 = S3 API, 9001 = web console (host ports 9002/9003 in docker-compose, because Sonar owns 9000)
EXPOSE 9000 9001

HEALTHCHECK --interval=10s --timeout=3s --start-period=10s --retries=5 \
  CMD wget -q --spider http://127.0.0.1:9000/minio/health/live || exit 1

ENTRYPOINT ["minio"]
CMD ["server", "/data", "--address", ":9000", "--console-address", ":9001"]
