# The React app as a production image: built with Node, served by nginx, which is also the app's single entry point
# (same origin for the SPA, /api and /ws; see nginx/templates/default.conf.template).
#
#   docker build -t seatlock/frontend:local frontend/        (`make images` builds it with the five services)
#
# Tests, lint and type checks do NOT run here: CI runs them as their own pipeline stage (P13). `npm run build` still
# type-checks (tsc -b), so a type error fails the image build too.

# ------------------------------------------------------------------------------------------------ 1. build dist/
# Same major as local development (frontend/.nvmrc: 24), pinned to the exact patch release.
FROM node:24.23.0-alpine3.25 AS build
WORKDIR /app

# Dependencies first: this layer is reused until package.json / package-lock.json change. `npm ci` installs exactly
# the lock file. npm's download cache lives in a BuildKit cache mount, so even a lock-file change re-downloads little.
COPY package.json package-lock.json .npmrc ./
RUN --mount=type=cache,id=seatlock-npm,target=/root/.npm \
    npm ci --no-audit --no-fund

COPY . .
RUN npm run build

# ------------------------------------------------------------------------------------------------ 2. serve with nginx
# The official nginx image, stable line (even minor), pinned by tag AND digest: the tag says what it is, the digest
# makes the bytes immutable (a re-pushed tag cannot change what we build on; supply-chain incidents like Trivy's in
# March 2026 are why). The digest is the multi-arch index's. To bump: pick the new tag on Docker Hub, then
#   docker buildx imagetools inspect nginx:<tag>    -> "Digest: sha256:..." (the index, first line)
# and replace both here in one commit; CI's Trivy stage then scans the result.
# Until P13 this was nginxinc/nginx-unprivileged, which stopped at 1.30.6 (19 Oct 2026) while 1.30.7/1.30.8 fixed 4
# CRITICAL nginx CVEs: the official image is rebuilt promptly, so we make it unprivileged ourselves (below).
FROM nginx:1.30.8-alpine3.24@sha256:8eb04fe3b385090e9aa02961f77398ad09b6bf33ab07f6669a5bb7acce22c0d3

# Run unprivileged as uid 101 ("nginx", already in the image), the same changes nginx-unprivileged makes:
# - no `user` directive (only root may switch users) and the pid file in /tmp;
# - temporary files in /tmp instead of /var/cache/nginx;
# - the stock default.conf (a server on port 80) removed: our template renders the only server, on 8080 (a port
#   above 1024, so no root and no NET_BIND_SERVICE capability);
# - the entrypoint renders the templates into /etc/nginx/conf.d at start-up, so that directory (and
#   /var/cache/nginx) belong to uid 101; the rest of /etc/nginx stays root-owned and read-only for the process.
# P14 (readOnlyRootFilesystem): emptyDir on /etc/nginx/conf.d, /tmp and /var/cache/nginx.
RUN set -eux; \
    sed -i '/^user /d' /etc/nginx/nginx.conf; \
    sed -i 's,^pid .*,pid        /tmp/nginx.pid;,' /etc/nginx/nginx.conf; \
    sed -i '/^http {/a\    client_body_temp_path /tmp/client_temp;\n    proxy_temp_path /tmp/proxy_temp;\n    fastcgi_temp_path /tmp/fastcgi_temp;\n    uwsgi_temp_path /tmp/uwsgi_temp;\n    scgi_temp_path /tmp/scgi_temp;' /etc/nginx/nginx.conf; \
    rm /etc/nginx/conf.d/default.conf; \
    chown -R 101:0 /etc/nginx/conf.d /var/cache/nginx; \
    chmod -R g+w /etc/nginx/conf.d /var/cache/nginx
USER 101

# The official entrypoint renders /etc/nginx/templates/*.template into /etc/nginx/conf.d/ with envsubst at start-up,
# substituting only variables that are set in the environment, so nginx's own $uri, $http_host, ... stay untouched.
# - PUBLIC_HOST and S3_PUBLIC_ENDPOINT feed the CSP. They have NO default here: every environment sets them
#   (docker-compose.app.yml, later Helm values), and 05-require-env.sh stops the start if one is missing.
# - GATEWAY_UPSTREAM: the gateway's service name, the same in compose and Kubernetes.
# - NGINX_ENTRYPOINT_LOCAL_RESOLVERS=1: the entrypoint puts the container's DNS servers (/etc/resolv.conf: Docker's
#   127.0.0.11, or the cluster DNS in Kubernetes) into NGINX_LOCAL_RESOLVERS for the `resolver` directive.
ENV GATEWAY_UPSTREAM=gateway:8080 \
    NGINX_ENTRYPOINT_LOCAL_RESOLVERS=1

COPY nginx/entrypoint/05-require-env.sh /docker-entrypoint.d/
COPY nginx/templates/ /etc/nginx/templates/
COPY --from=build /app/dist/ /usr/share/nginx/html/

EXPOSE 8080

# busybox wget exists in the alpine base; /healthz is answered by nginx itself (not proxied), so the check says
# "nginx serves", independent of the gateway.
HEALTHCHECK --start-period=10s --start-interval=2s --interval=15s --timeout=3s --retries=3 \
  CMD ["wget", "-q", "-O", "/dev/null", "http://127.0.0.1:8080/healthz"]

ARG GIT_SHA=unknown
ARG VERSION=unknown
LABEL org.opencontainers.image.title="seatlock-frontend" \
      org.opencontainers.image.source="https://github.com/NiranjanPT/seatlock" \
      org.opencontainers.image.revision="${GIT_SHA}" \
      org.opencontainers.image.version="${VERSION}" \
      org.opencontainers.image.licenses="NONE"
